# Discovery: starting points

Where to start for a subject, what to understand before a hard topic, and what to read next for a question. Module
`discovery` (`Discovery` is the port, `DefaultDiscovery` the implementation; controller `discovery/web/DiscoveryController`).
The chapters of one concept are in [connections.md](connections.md), alternatives and conflicts in
[compare-approaches.md](compare-approaches.md), the overlap of two books and related books in
[overlap-and-related.md](overlap-and-related.md); the graph the queries read is in
[../knowledge/concept-graph.md](../knowledge/concept-graph.md) and [../knowledge/overlap.md](../knowledge/overlap.md).

## What every query does

- **Only books ready for discovery** (`KnowledgeGraph.readyBooks()`, one query, the readiness of the book's current text). Other
  books are never searched; the result's `coverage` counts the catalog, the ready books and those read only in part, and
  lists up to 20 books that are not ready with the reason ("still being indexed" or "concepts, references and overlaps not
  worked out yet"). A book read only in part (`gaps` unreadable parts, `skipped` parts left unread of `parts`) carries
  `partial: true` everywhere it appears, and the notes say what that means for the result.
- **Notes explain every empty or limited result** (`notes: [{code, message}]`, stable codes): `NO_READY_BOOKS`,
  `BOOKS_NOT_READY`, `BOOKS_PARTLY_READ`, `BOOK_PARTLY_READ`, `NO_CONCEPT_MATCH`, `NOTHING_ON_SUBJECT`,
  `BOOKS_WITHOUT_EVIDENCE`, `MORE_BOOKS_THAN_SHOWN`, `READS_WITHOUT_PASSAGE`, `NO_PREREQUISITE_RELATIONS`, `ALL_FINISHED`, `NOTHING_RELEVANT`,
  `FINISHED_BOOKS_LEFT_OUT`, `RELEVANCE_UNAVAILABLE`, `CONCEPTS_BY_NAME_ONLY`, `SYNTHESIS_UNAVAILABLE`,
  `STATEMENTS_NOT_SUPPORTED`, `CLAIM_CHECK_UNAVAILABLE`, `NOT_ENOUGH_AUTHORS`, `NO_COMPARABLE_STATEMENTS`, `NO_CONFLICTS`, `NO_ALTERNATIVES`, `PAIRS_OF_OTHER_KIND`, `PAIRS_LIMITED`, `STANCE_UNAVAILABLE`, `PASSAGES_NOT_READABLE`. A result is never an empty list without a note that says why.
- **A stored run.** Each POST creates a `discovery_run` (kind, question, input, result, trace id) and returns it with `201`;
  `GET /api/discovery/runs/{id}` returns it again, `GET /api/discovery/runs?limit=` lists the newest, `DELETE /api/discovery/runs/{id}` (204, 404
  `DISCOVERY_RUN_NOT_FOUND`) removes a run and, by the foreign key cascade, its citations. A stored result that
  cannot be read comes back with the note `RESULT_UNREADABLE` instead of an error.
- **Citations of the same shape as an answer's.** The passages a result rests on are rows of `citation` with
  `discovery_run_id` (and no `message_id`; the table allows exactly one of the two). They are built by the same
  `CitationBuilder` through the public port `conversation/GroundedEvidence`, so a run citation has the narrowed span, pages,
  excerpt policy and reader link of a message citation, and `GET /api/citations/{id}` resolves it. The result refers to a
  citation by its `ordinal` in `run.citations`.
- **`GET /api/discovery/overview`**: the same coverage (exact counts) plus the first 100 ready books and the number of concepts they speak of and
  share; a screen shows it before anything is asked.
- Input: `subject`/`topic` at most 500 characters, `question` at most 2,000, `limit` 1 to 20 (subject) or 1 to 10 (next
  reads); `400 DISCOVERY_INPUT_INVALID`. `model` (`ModelSelection`) on the two syntheses selects the generation model
  (`400 MODEL_SELECTION_INVALID | MODEL_NOT_IN_CATALOG`); the prompt file's model is used without it.

## Evidence (subject books, next reads)

`Evidence` gathers, for a text and a set of books:

1. **Concepts**: `knowledge/ConceptMatcher` finds the concepts whose name or alias occurs in the text as words, then the
   nearest concepts by vector in the active embedding space (cosine at least 0.5, at most 8 in all). A text that cannot be
   embedded still matches by name (`CONCEPTS_BY_NAME_ONLY`).
2. **Passages**: the passage search over the ready books only, in groups of at most 200 books (a scope names no more), each
   group searched and judged on its own so that a ready book is not crowded out by other books, with
   the relevance decision on (40 passages judged, none kept for lack of better). A passage the decision judged relevant
   counts with its probability; one that was not judged counts at most 0.5. Without the decision the result says so
   (`RELEVANCE_UNAVAILABLE`).
3. **Score of a book** (0 to 1) = 0.7 x passage score + 0.3 x concept score. Passage score = 0.7 x the best passage + 0.3 x the
   mean of the next two (a missing one counts 0). Concept score = the best, over the matched concepts, of similarity x
   `min(1, ln(1 + mentions) / ln(11))`. A book with no passage and no concept mention has no evidence and is not ranked.

## subject-books

`POST /api/discovery/subject-books {subject, limit?}`. The books with evidence, best first (`limit` default 8): score,
number of passages, best relevance, concept mentions and the matched concepts, up to 3 places where the concepts are spoken
of (reader links) and the ordinals of its top 2 passages (citations whose claim is the subject). Ready books with nothing on
the subject are listed in `withoutEvidence` (up to 50). No generation call.

## prerequisites

`POST /api/discovery/prerequisites {topic, model?}`.

1. The topic is matched to concepts (at most 3 are the targets).
2. The prerequisites are the graph's: `concept_relation` rows of type `PREREQUISITE_OF` (`from` before `to`) of ready books,
   followed up to 3 levels from the targets, at most 20 concepts, nearest first. Each step names the concept it is needed
   for, the books that state it, and up to 3 places where books explain it.
3. When the graph states none, the result says so (`NO_PREREQUISITE_RELATIONS`) and lists where the topic itself is
   explained (`targetPlaces`); no generation call is made and `synthesis` is `NONE`. When no concept matches the topic,
   `NO_CONCEPT_MATCH` points to the passage search.
4. The explanation (`discovery/prerequisites`, structured output `schemas/prerequisites.json`; the overview is asked for only
   when two or more prerequisites have passages to explain them; with a single prerequisite shown there is no order to
   describe, `overviewStatus` is then `NOT_NEEDED`; `NOT_SUPPORTED` when several are shown and the passages did not support an
   order; `WRITTEN`; `NONE` without a synthesis): the passages given are the
   chunks the relations rest on (`evidence_chunk_id`) and a chunk where a ready book defines or explains the concept, read
   through `PassageRetriever.readChunks`. Two tries (the second asks for a shorter answer). A label that is not a passage of
   that prerequisite is dropped; a step left without a label has no explanation (`support: NONE`).
5. **Strict grounding**: the overview and each explanation go to `answer/claim-support` against the passages they cite
   (`GroundedEvidence.check`). `support` is `SUPPORTED`, `UNSUPPORTED` (shown marked, never removed or repaired),
   `UNCHECKED` (no verdict, or the check could not run) or `NONE` (no statement was written: the model gave none, or none
   whose labels name a passage of the book). If the model cannot be asked, `synthesis` is
   `UNAVAILABLE` with `synthesisProblem`, and the graph's prerequisites are returned without explanations.

## next-reads

`POST /api/discovery/next-reads {question, limit?, model?}`.

- Candidates are ready books whose owner reading status is not `FINISHED`; the finished ones are listed in `excluded`
  (`FINISHED_BOOKS_LEFT_OUT`; `ALL_FINISHED` when nothing is left).
- Ranking: the evidence score, plus 0.1 when a ready book that is `FINISHED` or `READING` refers to the book (a resolved
  `work_reference`; other referrers are named in `basis`), times `1 - 0.5 x overlap` where overlap is the largest
  `book_overlap.score` with a finished book. `basis` lists what the ranking rests on, `cautions` what to keep in mind (overlap of
  at least 20% with a finished book, an abandoned book, a book read only in part).
- Candidates that are not in the ranking are not dropped silently: those with no passage judged relevant and no concept
  mention are listed in `withoutEvidence` (the first 50, `withoutEvidenceTotal` counts all; note `BOOKS_WITHOUT_EVIDENCE`), those that rank below `limit` are counted
  in `notShown` (`MORE_BOOKS_THAN_SHOWN`). A listed read carries `reasonStatus`: `WRITTEN`, `NO_PASSAGE` (listed for the concepts it
  speaks of while no passage bears on the question, so no reason can be written; note `READS_WITHOUT_PASSAGE`), `NOT_WRITTEN`
  (the model wrote none its passages support) or `SYNTHESIS_UNAVAILABLE`.
- The reason (`discovery/next-reads`, structured output `schemas/next-reads.json`) is written for the books of the ranking
  from at most 3 of their own passages each and tied to the question; it may cite only that book's passages, is checked like
  the explanations above, and a book without a usable reason stays in the ranking with `reason: null`. The model never
  changes the order.

## Code locations

`discovery/Discovery`, `DiscoveryRun` (all result records), `discovery/internal/`: `DiscoveryLibrary` (ready books,
coverage), `Evidence`, `Places`, `SubjectBooksFinder`, `PrerequisitesFinder`, `NextReadsFinder`, `ApproachesFinder`, `OverlapViewer`, `RelatedBooksFinder`, `Synthesis` (generation
with two tries, claim check), `DiscoveryRuns` (the table), `DiscoveryStubs` (offline answers; test words `UNSUPPORTED`,
`FOREIGNLABEL`, `BADJSON`, `GENFAIL`). `conversation/GroundedEvidence` (port) and `conversation/internal/DefaultGroundedEvidence`.
Migration `V120_1__discovery_runs.sql`. Prompts `prompts/discovery/prerequisites.md`, `prompts/discovery/next-reads.md`, `prompts/discovery/approaches.md`.
Tests: `SubjectBooksIT`, `PrerequisitesIT`, `NextReadsIT`, `ConceptChaptersIT`, `EvidenceScoringTest`.
