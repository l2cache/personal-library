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
| Run | `.\gradlew.bat retrievalEval --args="..."` (class `EvalMain`; 4 GB of heap, `-PevalXmx=8g` for more) |
| Run the harness's own tests | `.\gradlew.bat retrievalEvalTest` (needs Docker; API keys are removed from the test JVM) |

Neither task is a dependency of `check` or `build`; `check` depends on `compileEvalJava` and `compileEvalTestJava` so the
harness cannot rot unnoticed. Production code is not changed by the harness: B0 is the real `PassageSearch.hybrid` (since Step R2b the candidate pool of 40 + 20 passages by cosine; the reports of earlier runs call the former equal-weight fusion B0, it is `B0.rrf` now), B0+F the
real `PassageRetriever`.

## How the lead runs it

The evaluation never touches the real database. It reads an isolated copy and writes only its own `eval_*` tables on that
copy (plus the `llm_call` and `prompt_revision` rows that the production gateways write on every call).

1. Dump inside the container to a file, copy it out, copy it into a second container on another port, restore there. The
   dump is never piped through the shell (PowerShell would re-encode a binary stream):

   ```powershell
   docker exec personal-library-postgres-1 pg_dump -U personal_library -Fc -f /tmp/eval.dump personal_library
   docker cp personal-library-postgres-1:/tmp/eval.dump D:/eval/eval.dump
   docker run -d --name pl-eval-pg -e POSTGRES_USER=personal_library -e POSTGRES_PASSWORD=evalpw -e POSTGRES_DB=personal_library_eval -p 55433:5432 pgvector/pgvector:0.8.7-pg18
   docker cp D:/eval/eval.dump pl-eval-pg:/tmp/eval.dump
   docker exec pl-eval-pg pg_restore -U personal_library -d personal_library_eval --no-owner /tmp/eval.dump
   ```

   Remove the copy afterwards with `docker rm -f pl-eval-pg`.
2. Set `PL_EVAL_DB_USER` and `PL_EVAL_DB_PASSWORD` (both default to `personal_library`) and the keys `PL_ANTHROPIC_API_KEY`,
   `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`.
3. Dry run, which makes no call and writes `dry-run.txt`:
   `.\gradlew.bat retrievalEval --args="--jdbc-url jdbc:postgresql://localhost:55433/personal_library_eval --out D:/eval/run1 --dry-run"`
4. Real run, which stops before the cap would be exceeded (the cap is required):
   `.\gradlew.bat retrievalEval --args="--jdbc-url ... --out D:/eval/run1 --max-spend-usd 150"`.
   A second call with the same `--out` repeats no paid call (see cache). Use forward slashes in `--out`: Gradle splits
   `--args` itself and can treat a backslash as an escape.

Options: `--max-spend-usd N` (required for a real run; not with `--dry-run` or `--stub`), `--strict-only`, `--source-passages N`, `--question-model`, `--cache-dir` (see the pilot), `--books ID,ID` or `--max-passages N`
(see restriction), `--config FILE` (JSON overrides of `EvalConfig`: quotas, models, prices, resamples, seed, failure limits),
`--no-filter` (skip the end-to-end retriever), `--variants LIST` (only these variants, see R2), `--rerank-model NAME`, `--concurrency N`, `--stub` (offline stub vendors, no
keys), `--db-user`, `--db-password`. Exit codes: 0 complete (or below target), 1 error, 2 refused, 3 shortfall or degraded,
4 stopped at the spend cap, 5 aborted for failed outputs.

### Pilot: strict measures and fixed source passages

A small, cheap run that asks only whether each variant retrieves the passage a question was written from:

- `--strict-only` skips the judge and the second judge and everything that needs a judgment: pooled recall, pooled MRR and hit,
  nDCG, the judged shares, kappa, the spot-check sheet (not written) and the AUC of unanswerable questions (type h is not
  generated). The report reports Recall@5, @10, @20 and @60, MRR@10 and hit@1 against the source passage, with the same intervals,
  paired comparisons, families and Holm correction, and states at the top that the mode is on and what it leaves out. The
  dry run says the same and has no judge rows. The variant for the retriever with the filter is chosen by strict measures in
  every mode (`--no-filter` skips that phase).
- `--source-passages N` takes the first N passages of the stratified order (`Sampler`: spread over books, kinds of section and
  positions, fixed seed) and writes the questions of every type from those passages. The library that is indexed and
  searched stays whole; this is not `--max-passages`. Without `--config` quotas it sets a to e to N each (minimum 80% of N)
  and f, g, h to 0; quotas in the file win, and the types f, g, h then use the same passages as seeds. Candidates and
  regeneration work per (passage, type): the overgeneration of a type is spread evenly over the passages, at least one
  candidate each, and a passage's first kept candidate is delivered before a second one of another passage. The report lists
  each source passage with its delivered question or the reason a candidate was dropped, per type; questions that share a
  passage are not independent. The dry run counts candidates for N passages.
- `--question-model vendor/model` sets the model that writes the questions (the validator stays `--config`'s).
- `--cache-dir DIR` reads and writes the cache of model results there instead of `<out>/cache`. The keys of the index phases
  (V0, V1, V2, V4 and their embeddings) depend on the passage, the prompt file and the model only, so a pilot started with
  the cache of an earlier run pays for the questions only; the dry run counts matching index entries there as paid. The
  prompt files of the new `--out` are the installed ones: an earlier run whose prompts were edited by hand has other keys.

Dry run of a pilot with 10 passages, 5 types, Haiku questions and validation (the defaults), strict-only, without the filter,
reusing the cache of an earlier run:

```powershell
.\gradlew.bat retrievalEval --args="--jdbc-url jdbc:postgresql://localhost:55433/<copy> --out D:/eval/run-pilot --cache-dir D:/eval/run-p20/cache --strict-only --source-passages 10 --no-filter --dry-run"
```

The real run is the same line without `--dry-run` and with `--max-spend-usd`.

### R2: the fusion options (`--variants r2`)

Recommendation R2 asks how the two legs should be fused. The variants below are built from the harness's own legs over the
original index (exact cosine, production's full-text logic), so they need no index-time call and use the same cached
questions; each is measured without the reranker and with it (`X+V3`: the reranker over the first `rerankCandidates` of X's
own list; every `X+V3` reranks its own X, proven by `R2VariantsTest`). `--variants` takes names or groups: `all` (default),
`basic` (the first evaluation) and `r2`. B0, B0.vec, B0.txt, B0.rrf, CTRL and R2.union are always computed (the parity checks read them); `r2`
adds V3, B0.rrf+V3 and what is below. An unknown name is refused before anything runs.

| Variant | List |
|---|---|
| B0.vec, B0.vec+V3 | the vector leg alone (production's own leg) |
| R2.w2, R2.w3, R2.w5 (+V3) | weighted RRF, k 60, vector weight 2, 3 or 5 against full text 1; `fusionVectorWeights` in `--config` (names follow the values) |
| R2.shape (+V3) | weighted RRF by query shape: a query of at most `shapeKeywordMaxTerms` (4) distinct words (as the full-text leg cuts them) and no question mark is keyword-like: vector 1, text 3; any other query is natural language: vector 3, text 1 (`shapeKeyword*Weight`, `shapeQuestion*Weight`) |
| R2.union (+V3; production's pool since R2b, see B0) | the full-text leg only adds candidates: the pool is the first `unionVectorK` (40) of the vector leg plus the first `unionTextK` (20) of the full-text leg, at most `rerankCandidates`; ordered by each member's exact vector similarity to the query (also for a passage only the full-text leg found), ties in the library order of the vector leg. The reranker then orders the pool |

Families: the unreranked options against B0.rrf (production's fusion before R2b) and the reranked ones against B0.rrf+V3, each Holm-corrected on its own. Metrics are
those of the report, Recall@60 included (the strict recall of the whole candidate list).

Only the R2 variants, reusing a cache that already holds the questions, the index results and V3's reranker pairs (the new
cost is the reranker pairs of lists that differ from B0's top 60): add `--variants r2` to the line of the earlier run, with the
same `--source-passages`, `--question-model`, `--strict-only` and `--cache-dir`, and another `--out`. Index results come from
the cache. Every R2 list is drawn from the first 60 of each leg, so when V3's pairs are cached at most 60 pairs per question are
new; the dry run prints that bound next to the worst case. Without `--strict-only` the pooled measures add judge calls for
the passages the new lists put in the pool.

### Guards

`DatabaseGuard` refuses port 55432 and the default compose project's database unless `--i-know` is given. `MigrationCheck`
refuses a copy whose latest applied Flyway version is not the highest migration of the code (the evaluation never migrates a
copy), before the application starts. Keys are read from the environment, sent only to the vendor's official host (the Voyage
client does not follow redirects), and never printed. Each generation and embedding call is checked against the vendor family
rule below.

`EvalIsolation` removes the application's start-up repairs (`IdentificationRecovery`, `InterruptedAnswers`) from the context,
which also has no web server, workers, batch poller or start-up queueing, and the application's file cache is
`<out>/appcache`. The context never writes to the library; the only rows it adds are the `eval_*` tables, the call log and the prompt revisions.

### Spend cap and token estimate

`--max-spend-usd` reserves the worst case of each call before it is made and settles after. All estimates (dry run,
reservation, report) use `Tokens`: characters / 3, characters / 2 for text that is mostly outside the Latin script. After each
major phase `UsageAudit` compares the ledger with the call log (`llm_call`) for this run: calls that failed after being billed
and retries are added to the ledger and the cap, and the retriever's own calls (its query embedding, its relevance decisions)
are measured there instead of estimated. Retries inside a gateway are only seen when the call log is read, after each phase, so a run can pass the cap by what one phase's unseen retries cost: set the cap with a margin. A run past the cap stops with status `STOPPED_AT_SPEND_CAP`, and `report.md` says so
and lists what was done.

### Restriction

`--books` (book ids) or `--max-passages N` (whole books chosen by seed until N passages, or the smallest book when none fits)
restricts the passages that are indexed and used as sources. B0 and the production retriever then search the same books
through production's book scope, so the comparison stays fair. The report names the restriction.

## What is measured

**Test set.** Passages are sampled with a fixed seed, stratified by book, section kind group and position in the book, from
the kinds that production retrieval searches (no contents, index, bibliography, publisher matter). Eight question types: a
factual, b conceptual, c how-to, d paraphrase, e keyword, f multi-passage (one book), g cross-book, h unanswerable. Targets and
minimums per type are in `EvalConfig` (together at least 400 answerable; at least 40 each for a to e, 30 for f and g, 30 for h).
By default questions are written and validated by Haiku (`EvalConfig.questionModel`, `validatorModel`), the cheapest model:
the owner's choice for cost. Haiku also writes the doc2query questions of V4, so with the default the test questions share
V4's wording and V4 is favoured; the other variants are not affected. For a fair V4 measurement write the questions with
another model (`--question-model`, e.g. `anthropic/claude-sonnet-5-5` or `openai/gpt-5.5`); the validator is set with
`validatorModel` in `--config`. Haiku validates less strictly than Sonnet: more ambiguous questions pass, which adds the same
noise to every variant. Candidates are
over-generated and dropped for stated reasons (generation failed, overlap too high, leaks its source, not answerable,
answerable from the source for h, not self-contained, duplicate, no partner passage, over quota); every drop is counted per type
and reported as a drop rate. Type d is filtered by an idf-weighted lexical overlap with its source (`Lexical`): above the
limit the question is regenerated with the shared terms forbidden, then dropped. A shortfall against the minimum is stated in
the status (`COMPLETE_WITH_SHORTFALL`, `COMPLETE_BELOW_TARGET`) and in the report, never passed silently. Each question
records its overlap, and results are also broken down by overlap tercile.

**Judgments.** For each question the pool is the union of the top 10 of every variant plus the question's sources. Sonnet
grades each pooled passage 0, 1 or 2 with the rubric in `eval-prompts/eval/judge.md`; a second judge from the other family
grades a random 15% and the report gives Cohen's kappa (and a quadratic-weighted kappa). `spotcheck.md` holds 50 pairs for the
owner to grade by hand. Type h questions that the judge finds a passage for (grade 2) are removed from h. A judgment that gets
no usable grade after three tries is stored as -1; it is never a grade 0 and never counts as not relevant. For every variant alike the passage is removed from the question's list before the pooled measures and nDCG are computed (strict measures need no judgment), the report gives each variant's share of its top 10 that failed, and an unanswerable question whose pool holds such a passage is undetermined: it is left out of the AUC and counted in the report.

**Failed outputs.** The report counts failed judgments, passages without a context (V2) and passages without generated
questions (V4). Above 1% of a kind (`degradedShare`) the run ends `COMPLETE_DEGRADED`, which outranks a shortfall status, and
the counts are at the top of the report; above 5% (`abortShare`) it ends `ABORTED_TOO_MANY_FAILURES` without results (the cache
keeps what was paid for).

**Variants.** B0 (production hybrid: the candidate pool, the best 40 of the vector leg and the best 20 of the full-text leg ordered by cosine; B0.vec and B0.txt are its legs, diagnostics; B0.rrf is production's hybrid before R2b, equal-weight reciprocal rank fusion k 60 of the two legs of 60, built from B0.vec and B0.txt, kept so that earlier reports stay reproducible), B0+F (the full retriever with its relevance
filter), CTRL (the harness's own exact hybrid over the original text and the stored vectors), V0 (the original text
re-embedded through the same gateway path as V1 and V2), V1, V2 (the text leg also reads the contextualised text), V3 (rerank
of the top 60 of B0, the pool; B0.rrf+V3 is the same reranker over B0.rrf, the V3 of the earlier reports with the model named by `--rerank-model`, default `rerank-2.5`), CTRL+V3 (the same reranker over CTRL),
V4 and V4.only, and V1+V3, V2+V3, V4+V3, V2+V4, V2+V4+V3 (reranking the lists of V1, V2, V4 and V2+V4).

**Why CTRL and V0.** Production's legs can be approximate (HNSW with relaxed order above 3,000 chunks, halfvec above 2,000
dimensions, capped term counts and a 20,000-candidate limit above 20,000 chunks) while the harness's are an exact scan, so a
variant built from the harness's legs differs from B0 by more than its own change. The paired comparisons therefore use the
baseline that differs from the variants by the change alone, each family corrected on its own (Holm, per measure):

| Family | Baseline | Variants |
|---|---|---|
| reranker over production's candidates | B0 | V3 |
| index-side changes | CTRL | V1, V2, V4, V2+V4 |
| index-side changes with the reranker | CTRL+V3 | V1+V3, V2+V3, V4+V3, V2+V4+V3 |
| prefix and context, same embedding path | V0 | V1, V2 |
| R2 options, no reranker | B0.rrf | B0.vec, R2.w2, R2.w3, R2.w5, R2.shape, R2.union |
| R2 options with the reranker | B0.rrf+V3 | B0.vec+V3, R2.w2+V3, R2.w3+V3, R2.w5+V3, R2.shape+V3, R2.union+V3 |

B0 against R2.union, B0.rrf against CTRL, V0 against CTRL, the legs, V4.only and the +F lists are shown as descriptive rows without correction. The
report header gives the parity of the harness's legs with production's: vector leg (same cosine scores place by place), text
leg (same passages in the same order) fused list (same order: CTRL against B0.rrf) and candidate pool (same order: the harness's R2.union against B0, which is production's pool; the parity of the production definition with the harness's reference), with a warning when any is under 98%, and the mean and
minimum cosine of V0 against the stored vectors.

**Metrics.** Recall at 5, 10 and 20 twice: strict (the question's source passages) and pooled (passages graded 2), and strict recall at 60; MRR at 10;
nDCG at 10 with the graded judgments; hit at 1. Per type, per book and per overlap tercile. Confidence intervals are
bootstrap intervals with at least 10,000 resamples and a fixed seed. Each comparison is paired on the same questions with a
bootstrap and a sign-flip randomisation test, reporting the difference, its interval, the p value, the effect size (Cohen's d on
the paired differences) and the Holm-adjusted p value. For type h the report gives the AUC of the top score as a separator of
answerable and unanswerable questions, with a score distribution. The results section starts with a note on how to read strict
against pooled recall and the judged shares (the share of each variant's top 10 and 20 that carries a judgment).

**Retriever with the filter.** The answerable questions are split by seed into two halves. The variant that gets the relevance
filter measured next to B0 is chosen on the selection half by the strict measures; B0+F, its port and that variant are reported
on the other half only.

**Latency.** The first questions are timed one at a time. The latency of the harness's legs (exact sequential scan) is not
comparable with B0's (HNSW, the planner); the report says so and only the rerank call time is meaningful.

**Index cost.** Each variant's extra index cost: calls, tokens, USD, extra vectors, and the extrapolation to 400,000 passages
(about 40 GB of vectors for the extra legs).

## Outputs

All in `--out`:

| File | Content |
|---|---|
| `report.md` | Status, failed outputs, parity, test set and drop rates, judgments and agreement, results with intervals, paired comparisons by family, the held-out half, unanswerable questions, latency, index-time cost, calls and spend by phase, consistency checks |
| `results.json` | The same numbers plus raw ranked lists per variant and question, all judgments, the passages, the parity, the failure counts and the two halves |
| `questions.json` | The test set with sources, overlap and the dropped candidates |
| `spotcheck.md` | 50 question and passage pairs with the judge's grade, a line for yours (not with `--strict-only`) |
| `dry-run.txt` | Calls, tokens and USD per phase (with `--dry-run`) |
| `prompts/` | The prompt files used, installed from the harness resources; edit them here to change a phase |
| `cache/` | (or `--cache-dir`) One JSON file per model result under `cache/<phase>/`, named by a hash of the prompt text, model and variables |
| `appcache/` | The application's own file cache (instead of the installation's) |

## Cache and dry run

Every model result is cached by the hash of everything the call was given, so a second run with the same `--out` makes no
vendor call, a changed prompt file invalidates only the phase that uses it, and a run that stopped continues where it was.
Rerank scores are cached per (query, document) pair and embeddings per text. The ledger of the report separates calls made
now from cache hits.

The dry run counts a cached result as already paid only when its key is the one a run would look up now. The index phases
(V0, V1, V2, V4 and their embeddings) derive their keys from the passages, prompt files and models, so a changed prompt, model
or passage is not counted. Phases whose inputs depend on earlier results (questions, validation, judging, rerank, the
retriever, the query embeddings) show 0 cached and their full price.

## Tests

`retrievalEvalTest` holds hand-computed metric cases, bootstrap and randomisation tests (known effect, identical variant,
seed reproducibility), the rank-fusion third leg (maximum over a passage's questions, ties), the lexical filter and quota
shortfall, the cache, the spend cap, the token estimate, the failure limits, the families and the held-out split, the dry-run
key matching, the Flyway and start-up-repair isolation, the command-line options, the Voyage client against a local server,
and `EvaluationIT`: every phase on three seeded books with stub vendors, B0 equal to the production search (also over a book
scope), CTRL+V3 and V0 against CTRL, the R2 variants (their own lists, the union's order, `--variants r2`) and the selection of variants, a planted oracle with strict recall 1, a random ranking inside the interval of chance, a
re-run without vendor calls, a changed prompt, the dry run, the spend cap, the call-log audit, degraded and aborted runs, a
shortfall and the command line.

## Pitfalls

- A prompt variable used only inside a mustache section counts as unused by the prompt validator; pass such text as one
  variable (as `bannedInstruction` and `situation` do). A prompt file that is invalid stops the run instead of counting as a
  failed call.
- Prices in `EvalConfig` (`defaultPrices`) are the vendors' list prices written down by hand, USD per million tokens: Anthropic
  first-party for Claude Haiku 5.5 (0.10 in, 0.50 out, prompts up to 100K tokens), Sonnet 5.5 (2 and 10) and Opus 5.5 (4 and 20),
  and the OpenAI and Voyage prices of the other entries. They are not read from any vendor, so check them against the vendors'
  pages before a run. A `prices` map in the `--config` file is merged into the table: it adds models and changes the models it
  names, and every other entry keeps its default. The dry run, the spend cap and the report use the table (the report names a
  model that is not in it and uses the fallback price).
- The default reranker is `rerank-2.5`; the vendor also offers `rerank-3`. Pass `--rerank-model` to measure another; the
  report names the model that was used.
- The harness reads the whole corpus and every variant's vectors into memory: raise `-PevalXmx` for a library of hundreds of
  thousands of passages, or restrict it with `--max-passages`.
