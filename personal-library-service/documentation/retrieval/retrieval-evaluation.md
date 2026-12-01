# Retrieval evaluation

A harness that measures, with confidence intervals and paired tests, whether three changes improve passage retrieval over
the production hybrid search: contextual embedding of passages (V1 a book and heading prefix, V2 a context written by
Haiku), a reranker (V3, Voyage rerank) and doc2query (V4, questions written by Haiku as a third rank-fusion leg). It is a
manual tool: nothing of it runs in `check`, `test`, `largeFileTest` or `timingTest`. `check` only compiles it.

Read this when you run the evaluation, read its report, change its prompts or add a variant.

## Code and tasks

| What | Where |
|---|---|
| Harness sources (Gradle source set `eval`, root package `retrievaleval`) | `personal-library-service/src/eval/java/retrievaleval/`, prompts in `src/eval/resources/eval-prompts/` |
| Harness tests (source set `evalTest`, task `retrievalEvalTest`) | `src/evalTest/java/retrievaleval/`; `EvaluationIT` runs every phase on Testcontainers with stub vendors |
| Run | `.\gradlew.bat retrievalEval --args="..."` (class `EvalMain`) |
| Run the harness's own tests | `.\gradlew.bat retrievalEvalTest` (needs Docker; API keys are removed from the test JVM) |

Neither task is a dependency of `check` or `build`; `check` depends on `compileEvalJava` and `compileEvalTestJava` so the
harness cannot rot unnoticed. Production code is not changed by the harness: B0 is the real `PassageSearch.hybrid`, B0+F the
real `PassageRetriever`.

## How the lead runs it

The evaluation never touches the real database. It reads an isolated copy and writes only its own `eval_*` tables on that
copy (plus the `llm_call` and `prompt_revision` rows that the production gateways write on every call).

1. Dump and restore into a separate container, on another port and under another compose project, for example:
   `docker exec personal-library-postgres-1 pg_dump -U personal_library -Fc personal_library > eval.dump`, start
   `pgvector/pgvector:0.8.7-pg18` as `pl-eval-pg` on port 55433, `createdb personal_library_eval`, `pg_restore` into it.
2. Set `PL_EVAL_DB_USER` and `PL_EVAL_DB_PASSWORD` (both default to `personal_library`) and the keys `PL_ANTHROPIC_API_KEY`,
   `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`.
3. Dry run, which makes no call and writes `dry-run.txt`:
   `.\gradlew.bat retrievalEval --args="--jdbc-url jdbc:postgresql://localhost:55433/personal_library_eval --out D:\eval\run1 --dry-run"`
4. Real run, stopping before the cap would be exceeded:
   `.\gradlew.bat retrievalEval --args="--jdbc-url ... --out D:\eval\run1 --max-spend-usd 150"`.
   A second call with the same `--out` repeats no paid call (see cache).

Options: `--config FILE` (JSON overrides of `EvalConfig`: quotas, models, prices, resamples, seed), `--no-filter` (skip the
end-to-end retriever), `--rerank-model NAME`, `--concurrency N`, `--stub` (offline stub vendors, no keys),
`--db-user`, `--db-password`.

### Guards

`DatabaseGuard` refuses port 55432 and the default compose project's database unless `--i-know` is given. Keys are read from
the environment, sent only to the vendor's official host (the Voyage client does not follow redirects), and never printed.
Each generation and embedding call is checked against the vendor family rule below. `--max-spend-usd` reserves the worst
case of each call before it is made and settles after; a run that reaches the cap stops with status `STOPPED_AT_SPEND_CAP`
and `report.md` says so and lists what was done.

## What is measured

**Test set.** Passages are sampled with a fixed seed, stratified by book, section kind group and position in the book, from
the kinds that production retrieval searches (no contents, index, bibliography, publisher matter). Eight question types: a
factual, b conceptual, c how-to, d paraphrase, e keyword, f multi-passage (one book), g cross-book, h unanswerable. Targets and
minimums per type are in `EvalConfig` (together at least 400 answerable; at least 40 each for a to e, 30 for f and g, 30 for h).
Questions are written by an OpenAI model and validated by a Sonnet model: the questions of a test set are not written by the
family that serves as judge or index model, so a variant is not scored against its own family's wording. Candidates are
over-generated and dropped for stated reasons (generation failed, overlap too high, leaks its source, not answerable,
answerable from the source for h, not self-contained, duplicate, no partner passage, over quota); every drop is counted per type
and reported as a drop rate. Type d is filtered by an idf-weighted lexical overlap with its source (`Lexical`): above the
limit the question is regenerated with the shared terms forbidden, then dropped. A shortfall against the minimum is stated in
the status (`COMPLETE_WITH_SHORTFALL`, `COMPLETE_BELOW_TARGET`) and in the report, never passed silently. Each question
records its overlap, and results are also broken down by overlap tercile.

**Judgments.** For each question the pool is the union of the top 10 of every variant plus the question's sources. Sonnet
grades each pooled passage 0, 1 or 2 with the rubric in `eval-prompts/eval/judge.md`; a second judge from the other family
grades a random 15% and the report gives Cohen's kappa (and a quadratic-weighted kappa). `spotcheck.md` holds 50 pairs for the
owner to grade by hand. Type h questions that the judge finds a passage for (grade 2) are removed from h.

**Variants.** B0 (production hybrid; B0.vec and B0.txt are its legs, diagnostics), B0+F (the full retriever with its relevance
filter), V1, V2 (the text leg also reads the contextualised text), V3 (rerank of the top 60 with the model named by
`--rerank-model`, default `rerank-2.5`), V4 and V4.only, and V1+V3, V2+V3, V4+V3, V2+V4, V2+V4+V3. CTRL is the harness's own
hybrid over the original text, kept to prove that its legs are production's: the report states the share of questions where
the vector leg has the same cosine scores, the text leg the same passages in the same order, and the fused list the same order
(equal scores may swap places in production, whose order for ties is up to the planner).

**Metrics.** Recall at 5, 10 and 20 twice: strict (the question's source passages) and pooled (passages graded 2); MRR at 10;
nDCG at 10 with the graded judgments; hit at 1. Per type, per book and per overlap tercile. Confidence intervals are
bootstrap intervals with at least 10,000 resamples and a fixed seed. Each variant is compared with B0 on the same questions
with a paired bootstrap and a sign-flip randomisation test, reporting the difference, its interval, the p value, the effect size
(Cohen's d on the paired differences) and the Holm-adjusted p value over all comparisons. For type h the report gives the AUC
of the top score as a separator of answerable and unanswerable questions, with a score distribution, and latency per query for
the first questions run one by one.

**Index cost.** Each variant's extra index cost: calls, tokens, USD, extra vectors, and the extrapolation to 400,000 passages
(about 40 GB of vectors for the extra legs).

## Outputs

All in `--out`:

| File | Content |
|---|---|
| `report.md` | Header and status, test set and drop rates, judgments and agreement, results with intervals, paired comparison with B0, unanswerable questions, latency, index-time cost, calls and spend by phase, consistency checks |
| `results.json` | The same numbers plus raw ranked lists per variant and question, all judgments and the passages |
| `questions.json` | The test set with sources, overlap and the dropped candidates |
| `spotcheck.md` | 50 question and passage pairs with the judge's grade, a line for yours |
| `dry-run.txt` | Calls, tokens and USD per phase (with `--dry-run`) |
| `prompts/` | The prompt files used, installed from the harness resources; edit them here to change a phase |
| `cache/` | One JSON file per model result under `cache/<phase>/`, named by a hash of the prompt text, model and variables |

## Cache

Every model result is cached by the hash of everything the call was given, so a second run with the same `--out` makes no
vendor call, a changed prompt file invalidates only the phase that uses it, and a run that stopped continues where it was.
Rerank scores are cached per (query, document) pair and embeddings per text. The ledger of the report separates calls made
now from cache hits.

## Tests

`retrievalEvalTest` holds hand-computed metric cases, bootstrap and randomisation tests (known effect, identical variant,
seed reproducibility), the rank-fusion third leg (maximum over a passage's questions, ties), the lexical filter and quota
shortfall, the cache, the spend cap, the refusal of port 55432, the Voyage client against a local server, and `EvaluationIT`:
every phase on three seeded books with stub vendors, B0 equal to the production search, a planted oracle with strict recall 1,
a random ranking inside the interval of chance, a re-run without vendor calls, a changed prompt, the dry run, the spend cap, a
shortfall and the command line.

## Pitfalls

- A prompt variable used only inside a mustache section counts as unused by the prompt validator; pass such text as one
  variable (as `bannedInstruction` and `situation` do). A prompt file that is invalid stops the run instead of counting as a
  failed call.
- Prices in `EvalConfig` are estimates; the dry run and the spend cap use them. Correct them in a config file when a vendor's
  price differs.
- The default reranker is `rerank-2.5`; the vendor also offers `rerank-3`. Pass `--rerank-model` to measure another; the
  report names the model that was used.
