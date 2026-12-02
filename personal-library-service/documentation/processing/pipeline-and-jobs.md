# Processing pipeline and jobs

The durable, per-book stage pipeline that runs after a book is catalogued: the job table, the engine that runs it, the
lease fence, the stage contract, status aggregation, restart behaviour and how to add a stage. Module `processing`. The
local stages are in [text-extraction.md](text-extraction.md), [printed-pages.md](printed-pages.md) and
[toc-location.md](toc-location.md); the model stages `TOC_PARSE` and `SECTION_MAP` are in
[toc-and-sections.md](toc-and-sections.md); `CHUNK` and `EMBED` are in [chunking.md](chunking.md) and
[embedding-spaces.md](embedding-spaces.md).

## Code locations

- Public API (package `processing`): `Stage`, `StageKey` (with the key constants), `StageContext` (the fence API),
  `StageCancelledException`, `StageOutcome`, `ProcessingService` (start, view, retry, `tocLocation`), `ProcessingView`,
  `TocLocation`.
- `processing/internal/JobEngine` - claims and runs jobs, the heartbeat, records outcomes, refreshes the book status;
  `JobRepository` - all SQL of `processing_job`; `StageRegistry` - collects the stage beans and validates the graph;
  `JobWorkers` - the polling threads (one owner id each); `ProcessingStarter` - queues jobs; `ProcessingProperties` -
  settings.
- `processing/web/ProcessingController` - `GET /api/books/{id}/processing`, `POST /api/books/{id}/processing/retry`.
- Table `processing_job` (migrations `V060_1__processing.sql`, `V123_1__processing_job_runnable_since.sql`).
- Tests: `PipelineRunsLocalStagesIT`, `JobRecoveryIT`, `StageFencingIT` (competing workers, lease loss, heartbeat
  failures, shutdown), `StageGraphTest`, `CoreBeforeEnrichmentIT` (claim order and the wait limit); `AbstractPipelineIT` is
  the base class.

## Flow

1. `catalog` publishes `BookCatalogued` in the transaction that makes the book ready (see
   [../catalog/catalog-ready-processing.md](../catalog/catalog-ready-processing.md)). `ProcessingStarter` handles it
   after commit and creates one `processing_job` row per registered stage (`PENDING`, unique per book and stage).
2. Worker threads call `JobEngine.runOne(owner)`; every thread has its own owner id (`engine-<uuid>/worker-<n>`). One
   `UPDATE ... WHERE id = (SELECT ... FOR UPDATE SKIP LOCKED LIMIT 1)` reserves the oldest job that is due and whose
   predecessor stages are all `DONE` or `SKIPPED`, a core job before any enrichment job (see "Claim order"). A job is due when it is `PENDING` and `run_after` has passed, or
   `RUNNING` with an expired lease (its worker is gone). The claim sets `RUNNING`, the owner and the lease and
   increments `claims`; taking over an expired lease also increments `reclaims`.
3. If the stage `requiresTextLayer()` and the book has no text layer, the job is marked `SKIPPED` with the summary
   "Skipped: the PDF has no text layer" and nothing runs.
4. Otherwise the stage runs with no engine transaction and with the job's `trace_id` as the model trace. A
   virtual-thread heartbeat renews the lease every third of the lease time (see "The fence").
5. Outcomes. The stage returns `DONE` or `SKIPPED` with a one-line `summary`; an exception from the stage is a failed
   attempt: `attempts + 1`, back to `PENDING` with exponential backoff (`retry-backoff`, doubling) until `max-attempts`,
   then `FAILED` with `error`, and the stages behind it become `BLOCKED`. A `StageCancelledException` is not a failure
   (see "Attempts").
6. After every state change `JobEngine.refresh` recomputes `book.indexing_status` (`JobEngine.aggregate`); see "Book
   status".

## Claim order

Core stages of every book run before the enrichment stages (`Stage.enrichment()`) of any book. The claim runs one
query twice, oldest job first (`created_at, id`) in both passes. The first pass considers the jobs of core stages and the
enrichment jobs that have been runnable for `enrichment-max-wait` (default 2 h; `0` switches the exception off). Only
when it finds nothing does the second pass consider every job. The stage graph in the query carries an `enrichment` flag
per stage.

- An enrichment job counts as waiting since it became runnable: both its `run_after` (its creation, a re-queue or the end
  of a retry delay) and `runnable_since` must be older than the wait. `runnable_since` is the moment all predecessors of
  a `PENDING` job finished; `JobRepository.markRunnable` sets it, and clears it while a predecessor is unfinished,
  in the transaction of `JobEngine.refresh`, which runs after every state change of the book. A long upload therefore
  does not promote enrichment whose predecessors finished recently.
- The planner reads the active rows (`PENDING` and `RUNNING`, see `processing_job_claim_idx`) and sorts them, so a pass
  costs time proportional to the number of active jobs; it does not stop at the first runnable row. Measured with 24,000
  active rows (3,000 books of 13 stages): with a core job present, the first pass takes 62-68 ms; with only enrichment
  left, the first pass takes 5-6 ms and the second 80-93 ms. `markRunnable` costs about 0.4 ms per refresh. Finished,
  failed and blocked rows cost nothing.
- `runnable_since` is repaired, not guaranteed: a crash between a state change and the refresh of its book leaves a
  runnable job with NULL. Such a job is not promoted, but the second pass still runs it, and the next refresh of its book
  sets the value.
- Uploading 100 books at once makes each book ready for questions after its own core stages, not after the summaries and
  knowledge extraction of the books before it; enrichment fills in once no core job is runnable.
- A running stage is never pre-empted: the next claim prefers core. A core stage that waits for a batch
  (`AWAITING_BATCH`) frees its worker, which may run enrichment meanwhile. A `RUNNING` enrichment job with an expired
  lease is taken over like any other, once no core job is runnable.
- Enrichment jobs queued again (a version bump re-queues `LINK_KNOWLEDGE` of every book at startup) have the `run_after`
  of the re-queue, so they stay behind the core stages of new uploads.
- Trade-off: with an unbroken stream of uploads enrichment waits, for at most `enrichment-max-wait` after it became
  runnable; then it competes as a core job by age. That bounds starvation at the price of enrichment sometimes running
  ahead of the core stages of the books uploaded after it.

## The fence

An execution is identified by `(lease_owner, claims)`. It may change the job row or write stage output only while the
row still carries that identity.

- Every state change of the job (`finish`, `fail`, `release`, `heartbeat`) is an `UPDATE` with `WHERE lease_owner = ? AND
  claims = ?`; a stale execution matches no row.
- Stage output goes through the `StageContext` the stage receives, never around it:
  - `context.fenced(work)` runs `work` in one transaction that first locks the job row `FOR SHARE` under the fence
    condition and throws `StageCancelledException(LEASE_LOST)` when the row is not ours. Use it for intermediate output
    (a batch of pages). The share lock keeps the job from being taken over while the transaction is open.
  - `context.complete(work)` does the same with `FOR UPDATE`, runs the final writes and marks the job `DONE`/`SKIPPED`
    with the returned outcome, in the same transaction. Output and completion commit together or not at all.
  - `context.checkActive()` is the cooperative cancellation point. A stage MUST call it at least once per page, batch or
    model call; it throws `StageCancelledException` when the lease was lost or the application is shutting down.
- The heartbeat renews the lease every `lease / 3`. A failed renewal (database hiccup) is retried every
  `min(lease / 10, 1 s)` until the lease deadline of the last successful renewal. When it cannot renew in time, or the
  renewal finds the job taken over, it flags the execution lost and the stage's next `checkActive()`/`fenced()` throws.
  A stage that was cancelled writes nothing more and the engine does not touch the job (the new owner has it, or the
  lease expires and the job is reclaimed).

## Attempts: crashes and shutdowns are not failures

- `attempts` counts failed executions (an exception from the stage). Only they lead to `FAILED`.
- `reclaims` counts takeovers of an expired lease (a crashed or stalled worker). A job whose lease expired with
  `reclaims >= max-reclaims` (default 5) is set `FAILED` by the next `runOne` (its workers keep disappearing, so the
  stage probably kills the process), and the stages behind it become `BLOCKED`.
- A graceful stop (`JobWorkers.stop`) tells running executions to stop; each calls `release`: the job goes back to
  `PENDING`, due immediately, `attempts` unchanged. A restart continues at once instead of waiting for the lease.
- A lost lease (`LEASE_LOST`) consumes nothing: the other owner's result stands.

## A stage that waits for its turn

A stage whose runs are limited in the application (`LINK_KNOWLEDGE` and `OVERLAP`: a few at a time, the settings
`personal-library.knowledge.link-concurrency` and `overlap-concurrency`, default 4 each) throws `StageBusyException(message, retryAfter)` when the turn has no free place. `JobEngine` answers with `JobRepository.busy`: the job is `PENDING` again, `run_after` =
now + `retryAfter`, the message is the summary, no attempt is used, `waiting_since` is untouched. Unlike
`StageWaitingException` there is no horizon after which the job fails and the pause does not grow, so a book may wait for any
number of other books' runs. The worker is free at once. `ProcessingService.runSoon(book, stage)` makes such a queued job due
now (the stage calls it when it releases a place, once for each free place). Which book goes next is the stage's rule (`KnowledgeLocks`, see
[../knowledge/overlap.md](../knowledge/overlap.md)). The processing view shows the stage as `Waiting` with that summary.

## Book status

`JobEngine.aggregate(jobStatuses, noTextLayer)`, derived from the states of the job rows only:

| Job states | Status |
|---|---|
| any `FAILED` | `FAILED` (the stages behind it are `BLOCKED` until a retry) |
| none started (all `PENDING`) | `PENDING` |
| some `DONE`/`SKIPPED`, some not finished, none awaiting a batch | `RUNNING` |
| any `AWAITING_BATCH` (and none failed) | `AWAITING_BATCH` |
| any `BATCH_INCOMPLETE` (none failed) | `BATCH_INCOMPLETE` |
| every job `DONE` or `SKIPPED`, the text has no text layer | `NO_TEXT_LAYER` |
| every job `DONE` or `SKIPPED` | `READY` |

A `DONE` job that ended degraded (below) counts as `DONE`: it does not hold the book back, and the processing view
shows its reason.

`NO_TEXT_LAYER` and `READY` therefore appear only when every stage finished, so a client may stop polling on
`READY`, `FAILED` and `NO_TEXT_LAYER`. `READY` means "every registered stage finished", which today is "text, printed
page labels, contents location and the section tree are stored". It does not mean that the book can be used in chat or
discovery: no stage sets
such a readiness, and the UI shows `READY` as "Ready for questions" when the book is also embedded, see [embedding-spaces.md](embedding-spaces.md). The stage list in the processing resource says what
each stage did. When a stage is added to the application, the existing books get its job at the next start and their
status returns to `RUNNING` until it finishes; the stage list shows why.

The refresh runs under a per-book advisory lock and writes through `catalog.IndexingProgress`, which also publishes
`BookMetadataChanged` so the grid card follows.

**Books without a text layer.** The rule is in the engine; no registered stage reads the text, so none is skipped
(`StageFencingIT` exercises the rule with a test stage). `COVER`, `PAGE_LABELS` (the PDF's own labels still apply) and `TOC_LOCATE` (the owner's
pages and the PDF outline still apply) run for every book. A stage that reads the text declares `requiresTextLayer()`;
for a book without text layer the engine marks it `SKIPPED` with the reason above, so the aggregate settles at
`NO_TEXT_LAYER` as soon as the other stages are done.

## Restart and recovery

- Everything is in tables. A process that dies leaves `RUNNING` rows whose lease runs out (default 60 s); any worker then
  retakes them without counting a failed attempt.
- After startup `ProcessingStarter.enqueueAll` visits every catalog-ready book and creates the jobs it lacks. This covers
  books catalogued before the pipeline existed, a crash between the upload commit and the delivery of the event, and
  stages added to the application.
  `personal-library.processing.startup-enqueue=false` switches the pass off, for a process that must not touch the existing
  books on start (a second instance, maintenance); `ProcessingStarter.enqueueAll` can still be called. `ProcessingStartupIT`
  runs the pass through the `ApplicationReadyEvent`.
- `POST /api/books/{id}/processing/retry` puts `FAILED` and `BLOCKED` jobs, and the `DONE` ones that ended degraded,
  back to `PENDING` with a fresh budget (`attempts` and `reclaims` reset). The stages behind a degraded one are queued
  again too (they wait for it, as the ones behind a failed stage do). Nothing else re-runs a finished stage except the
  rules under "Soft dependencies, versions and re-queueing".
- `BLOCKED` is the state of a stage that waits behind a `FAILED` one. It is not in the claim index
  (`processing_job_claim_idx` covers only `PENDING` and `RUNNING`), so failed books cost the claim query nothing.

## The stage contract

A stage is a Spring bean implementing `Stage`: `key()`, `after()` (its predecessors, default none),
`requiresTextLayer()` (default false), `prepare`, `runOnline`, and for batch mode `supportsBatch`, `toBatchRequests`,
`applyBatchResults`. A stage that does not support batch mode runs through `prepare` + `runOnline` in either indexing
mode; one that does is run in rounds, see "Batch mode". All methods receive the `StageContext`.

## Indexing mode and batch mode

**The mode is a property of the book** (`book.indexing_mode`, `catalog.IndexingMode` `SYNC | BATCH`), not a flag passed
around. The owner chooses it at upload (`UploadMetadata.indexingMode`, default `SYNC`: a new book is ready for questions
within minutes and the owner pays the online price; batch is opt-in because it trades up to a day of waiting for about
half the price) and can change it any time with `POST /api/books/{id}/indexing {"mode": "SYNC" | "BATCH"}`
(`IndexingController`, `ProcessingService.switchMode`, `JobEngine.switchMode`). The claim reads the mode from the book
when it reserves a job, so a switch takes effect for every stage that starts afterwards; a stage that is running finishes as
it began. `processing_job.mode` only mirrors it for display.

Only stages with `supportsBatch()` use batches: `TOC_PARSE` (the contents windows) and `EMBED` (the embedding requests). Every
other stage, and the classification decisions inside `SECTION_MAP`, run online in both modes. The book is catalog-ready,
readable and downloadable throughout: catalog-ready processing is always synchronous and the stages before the batch ones
(`COVER`, `EXTRACT_TEXT`, `PAGE_LABELS`, `TOC_LOCATE`) are local.

**A round of a batch-capable stage** (`JobEngine.runWithBatches`), every time the job is claimed:

1. `prepare`; read the settled, unconsumed batches of the book and stage (`BatchGateway.settled`); `applyBatchResults` with their
   items (in either mode: a book switched to `SYNC` keeps what the vendor already answered); `consume` them.
2. In `SYNC` mode: `runOnline` (it does only what is missing and completes).
3. In `BATCH` mode: if a batch of the stage is still unsettled, suspend again without submitting (a retried or reclaimed
   execution never pays twice); else ask `toBatchRequests` for what is missing; nothing missing means `runOnline`; work the vendor cannot batch, or
   `batch-max-rounds` submits used up, or a vendor refusal of the batch (`BATCH_NOT_AVAILABLE`, `MODEL_REQUEST_REJECTED`, `VENDOR_REDIRECT_REFUSED`) means
   `BATCH_INCOMPLETE`; otherwise `BatchGateway.submit` and suspend.
4. **Suspend** is `JobRepository.awaitBatch`: the job becomes `AWAITING_BATCH`, `batch_rounds` grows by one for a new submit, no
   attempt is used, the lease is released, the summary says it waits. It only succeeds while the book is still in `BATCH` mode;
   if the owner switched meanwhile the batches are abandoned and the job released instead. A suspension that lost its lease leaves
   the batches alone (the new owner of the job follows them).
5. **Wake.** `JobEngine.wakeSettledBatches` (before every claim, at most once per poll interval) asks the model layer which
   `AWAITING_BATCH` jobs have no unsettled batch left and puts them back to `PENDING`, due now. A job whose batch was lost or
   cancelled is woken the same way. The state is in the tables, so a restart continues where it stopped.

`StageOutcome` `DONE` follows from the final `runOnline`; a stage with an unfinished batch is never `DONE`. The soft and hard
dependents of a waiting stage wait for it (`AWAITING_BATCH` is not a finished state): `SECTION_MAP` waits for the contents batch.
Failures: a vendor refusal at submit is an ordinary failed attempt, a rejected key is `FAILED` at once, an unreachable vendor is
`StageWaitingException` (no attempt used). The aggregate status of the book is `AWAITING_BATCH` while any job waits and none
failed. The processing view and `GET /api/books/{id}/processing` show, for a waiting stage, `batch`: vendor, `submittedAt`,
`expiresAt`, requests and how many the vendor has `done` or `failed`, and a `detail` (a failing status check, an unconfirmed
submit). The vendor side is in [../model/batch.md](../model/batch.md).

**Batch indexing could not finish (`BATCH_INCOMPLETE`).** A job status of its own, not a failure: the stage summary reads
"Batch indexing could not finish: <reason>, N of M requests done", no attempt is consumed, nothing is sent online, the stage is
not claimed again and the state survives restarts. The book's aggregate status is `BATCH_INCOMPLETE` (a distinct card badge).
The owner chooses:

- "Try the batch again": `POST /api/books/{id}/processing/retry` also takes `BATCH_INCOMPLETE` stages back to `PENDING` and
  resets `batch_rounds` and attempts; answered requests are kept and only the missing ones go into a new batch.
- "Finish with synchronous indexing (full price)": `POST /api/books/{id}/indexing {"mode":"SYNC"}` releases the stage and gives
  up outstanding batches; the missing work is done online. An unknown mode is `400 INDEXING_MODE_INVALID`; the mode is part of
  the book detail and so of its ETag.

The processing view gives the sentence as `summary` and the tally as `batch` (`done`, `requests`).

**Retry** (`POST /api/books/{id}/processing/retry`) puts failed stages back and resets `batch_rounds`.

## Soft dependencies, versions and re-queueing

- `Stage.softAfter()` names predecessors that must have finished but whose failure does not block the stage: the claim
  accepts `DONE`, `SKIPPED`, `FAILED` and `BLOCKED` for them, and `StageRegistry.dependents` (what a failure blocks)
  ignores them. `SECTION_MAP` uses it for `TOC_PARSE`: a contents that cannot be read shows as a failed stage and the
  section map falls back.
- A stage that completes (`DONE` or `SKIPPED`) queues its soft dependents again when they already finished
  (`JobEngine.settle`): the fallback they made without it is rebuilt, once. A soft dependent that is running when the
  stage completes has its own completion turned into a new run: `JobRepository.finish` puts the job back to `PENDING`
  (attempts reset) when a soft predecessor finished after the execution started.
- `Stage.outdated(bookId)` (default false) lets a stage say that the output of its finished job no longer fits the
  book although neither code nor text changed: `CHUNK` when the chunking settings changed, `EMBED` when the book lacks
  vectors in the active embedding space. `JobEngine.enqueue` asks it for `DONE`/`SKIPPED` jobs only (a failed job waits for
  the retry endpoint) and queues the stage with everything behind it, exactly as for a version change, unless the
  stage answers false to `outdatedInvalidatesDependents()` (default true): then only the stage itself is queued. `EMBED`
  does so, because a space that lacks vectors is something to fill, not a change of what the stages behind it read. It
  must be cheap and must not write.
- `StageOutcome.supplementary` (`StageOutcome.supplementary(summary)`): a finished stage whose output changes nothing the
  stages behind it read. `settle` then does not queue its soft dependents again. `EMBED` ends this way unless its run stored vectors in the active space (`chunk_embedding.created_at` not before the job's
  `started_at`) and a stage behind it has finished (`EmbedStage.dependentsReadLess`, derived from stored rows, so a
  rolled back completion or a restart cannot lose it; a dependent that finished while the run stored vectors is queued
  again too). A run that only filled the space a switch is filling stores nothing in the active space: `CLASSIFY`,
  `EXTRACT_KNOWLEDGE`, `LINK_KNOWLEDGE` and `OVERLAP` do not run again and no tag is replaced. A retry that stores vectors
  the active space lacked, or re-chunked text, completes normally and queues them as before.
- **Recipe: soft + hard rerun.** `CHUNK` depends hard on `SECTION_MAP` and softly on it as well (`after` and `softAfter`):
  the hard edge makes it wait for the section map, the soft edge makes it run again whenever the section map finishes
  again (a rerun after `TOC_PARSE` finished late, a version bump, a new text generation). `EMBED` does the same for `CHUNK`.
  A stage that must follow a predecessor's *every* result, not only its first, declares both.
- `Stage.version()` is the version of a stage's output; `processing_job.stage_version` records the version a job last
  ran with: it is set when the job is created and when it is claimed. `JobEngine.enqueue` (every upload, and every
  startup for every catalog-ready book) queues again the finished jobs whose stage has a higher version, with every
  stage behind them; a job that failed or was blocked at the current version is not queued again by it (only the retry
  endpoint does that, so a persistent failure does not repeat its paid calls on every start). Raise it when the output
  of a stage changes, so that the books processed earlier get the new output.
- **Degraded outcome.** A stage that ends with a usable fallback because a vendor call failed returns
  `StageOutcome.degraded(summary, reason)` (a model that answered something unusable is not degraded: that is final).
  While attempts are left the engine puts the job back to `PENDING` with the normal backoff (`attempts + 1`, the reason
  and summary stay visible); on the last attempt the job is `DONE` with `degraded_reason`. `ProcessingView.StageView`
  and `GET /api/books/{id}/processing` carry `degradedReason`; a degraded job is retried by the retry endpoint.
- `EXTRACT_TEXT` queues every stage behind it again in the transaction that makes a new text generation: what was
  computed from the old text (labels, contents, sections) is stale. Stages reuse their stored model answers when the
  text they were given is unchanged.

## Rules

- A stage MUST write its output only through `StageContext.fenced` / `complete`. Reason: only they verify that the
  execution still owns the job; any other write can come from a stale execution.
- A stage MUST call `checkActive()` per page, batch or model call and let `StageCancelledException` propagate. Reason:
  prompt cancellation after a lost lease or on shutdown.
- A stage MUST be idempotent: a crash, a lost lease or a retry runs it again. Output that readers see MUST be replaced
  atomically in `complete` (for example by switching a generation, as `EXTRACT_TEXT` does), never appended.
- A stage MUST keep memory bounded by a constant, not by the size of the book (stream pages, write in batches). Reason:
  books have up to 2,000 pages and 200 MB.
- A stage MUST keep each `fenced` transaction short (one batch). Reason: the transaction holds a share lock on the job
  row, which delays the heartbeat.
- A stage MUST NOT swallow an I/O error as a result for the unit it was processing; it propagates it so the attempt
  fails and is retried.
- Stage keys MUST match `[A-Z][A-Z0-9_]*`; the claim query inlines them. `StageKey` enforces this.
- Local stages MUST NOT call a model. A stage that does (`TOC_PARSE`, `SECTION_MAP`, and `TOC_LOCATE` for its tie-break)
  MUST store each answer through `fenced` with a hash of its input and reuse it on a repeated run
  ([toc-and-sections.md](toc-and-sections.md)).
- A batch-capable stage MUST derive `toBatchRequests` from what is stored (never from what it submitted before) and make
  `applyBatchResults` idempotent. Reason: a run repeats after a crash, a lost lease or a retried round, and an answer applied
  twice must change nothing.
- A batch-capable stage's `runOnline` MUST do only what is still missing. Reason: the engine calls it to finish the work when
  nothing is left to batch, when the rounds are used up and in `SYNC` mode after a switch.
- The engine MUST NOT be started in a test context that does not drive it: tests set
  `personal-library.processing.workers-enabled=false` (`AbstractIntegrationTest`) and call `runUntilIdle()`.
- A test that drives the engine MUST run with `personal-library.processing.startup-enqueue=false` (`AbstractIntegrationTest`
  sets it) and see only its own books. Reason: the startup pass of every new context requeues the finished jobs of the books of
  earlier test classes, and `runUntilIdle()` runs every due job of the database. Tests that check the startup pass call
  `ProcessingStarter.enqueueAll()` themselves.

## How to add a stage

1. Add a `StageKey` constant (or build the key in your module) and a `@Component` implementing `Stage` with
   `after()` naming its predecessors and `requiresTextLayer()` if it reads the text. No other file lists stages:
   `StageRegistry` collects the beans and fails the startup on a duplicate key, an unknown predecessor or a cycle.
2. Do the work with `checkActive()` at every unit; write intermediate output with `context.fenced`; finish with
   `return context.complete(jdbc -> { ...final writes...; return StageOutcome.done(summary); })`. A stage without
   output of its own (it calls another service) may just return the outcome.
3. When its output can become stale without a code or text change, implement `outdated`.
4. Add the display name to the UI's `features/processing/stages.ts`.
5. Existing books get the new job at the next start.

## Settings

`personal-library.processing.*` (`ProcessingProperties`): `workers-enabled` (true), `startup-enqueue` (true; see "Restart and recovery"), `workers` (2),
`poll-interval` (1 s), `lease` (60 s), `max-attempts` (3, failed executions), `max-reclaims` (5, takeovers of an expired lease), `retry-backoff`
(5 s), `batch-max-rounds` (3), `enrichment-max-wait` (2 h, see "Claim order"). Negative durations and counts below 1 fail the
startup. Batch polling is `personal-library.models.batch.*` ([../model/batch.md](../model/batch.md)).

## How to make a stage batch-capable

1. Return `true` from `supportsBatch`. Make `toBatchRequests` return `GenerationWork` / `EmbeddingWork` for what is missing, with
   a `key` that identifies the request (the answer comes back under it); an empty list when nothing is missing.
2. `applyBatchResults` stores each answered item through `context.fenced`, the way the online path stores its answer; an item
   without an answer (`Item.answered()` false) is skipped: the next round asks for it again.
3. Keep `runOnline` as the complete path. `EmbedStage` (plan, obtain, store) and `TocParseStage` / `TocParser` (a collector that
   gathers the windows without a stored answer instead of calling the model) are the two examples.
4. Test it with the stub: `BatchIndexingIT` and `BatchLifecycleIT` drive the engine and the poller by hand.

## Enrichment stages

`Stage.enrichment()` marks a stage that adds to a book but is not needed to answer questions about it (CLASSIFY, SUMMARIZE, EXTRACT_KNOWLEDGE, LINK_KNOWLEDGE, OVERLAP). Such
stages are left out of the book's `indexing_status` and batch hint and are reported with `enrichment: true` in
`GET /api/books/{id}/processing`. CLASSIFY runs after `CHUNK` and, softly, after `EMBED` (see
[classify-stage.md](classify-stage.md)); SUMMARIZE runs after `CHUNK` only (see [../knowledge/summaries.md](../knowledge/summaries.md)), so a re-run of embedding or classification does not queue it again. The knowledge stages follow it: `EXTRACT_KNOWLEDGE` after `CHUNK` (and softly after `EMBED`), `LINK_KNOWLEDGE` after it, `OVERLAP` after `LINK_KNOWLEDGE` and `EMBED` (see [../knowledge/concept-graph.md](../knowledge/concept-graph.md), [../knowledge/overlap.md](../knowledge/overlap.md)). A new stage reaches the books indexed before it through the jobs the start-up enqueue creates for missing stages; nothing earlier runs again. `Stage.proceedsWhileOwnerDecides()` (true for CLASSIFY) releases the soft dependency on a predecessor that is
`BATCH_INCOMPLETE` (waiting for the owner) as well as on a finished one; such a stage must not start a new vendor batch
while another stage of the book waits for the owner (the engine makes it wait, the view marks it `waitingForOwner`). The memoised model answers of a stage go through `processing/StageMemo`
(table `stage_model_result`).
