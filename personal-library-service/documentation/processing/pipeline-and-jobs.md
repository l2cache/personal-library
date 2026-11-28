# Processing pipeline and jobs

The durable, per-book stage pipeline that runs after a book is catalogued: the job table, the engine that runs it, the
stage contract, status aggregation, restart behaviour and how to add a stage. Module `processing`. The local stages are
in [text-extraction.md](text-extraction.md), [printed-pages.md](printed-pages.md) and [toc-location.md](toc-location.md).

## Code locations

- Public API (package `processing`): `Stage`, `StageKey` (with the key constants), `StageContext`, `StageOutcome`,
  `ProcessingService` (start, view, retry, `tocLocation`), `ProcessingView`, `TocLocation`.
- `processing/internal/JobEngine` - claims and runs jobs, records outcomes, refreshes the book status;
  `JobRepository` - all SQL of `processing_job`; `StageRegistry` - collects the stage beans and validates the graph;
  `JobWorkers` - the polling threads; `ProcessingStarter` - queues jobs; `ProcessingProperties` - settings.
- `processing/web/ProcessingController` - `GET /api/books/{id}/processing`, `POST /api/books/{id}/processing/retry`.
- Table `processing_job` (migration `V060_1__processing.sql`).
- Tests: `PipelineRunsLocalStagesIT`, `JobRecoveryIT`, `StageGraphTest`; `AbstractPipelineIT` is the base class.

## Flow

1. `catalog` publishes `BookCatalogued` in the transaction that makes the book ready (see
   [../catalog/catalog-ready-processing.md](../catalog/catalog-ready-processing.md)). `ProcessingStarter` handles it
   after commit and creates one `processing_job` row per registered stage (`PENDING`, unique per book and stage).
2. Worker threads call `JobEngine.runOne()`: one `UPDATE ... WHERE id = (SELECT ... FOR UPDATE SKIP LOCKED LIMIT 1)`
   reserves the oldest job that is due and whose predecessor stages are all `DONE` or `SKIPPED`. A job is due when it is
   `PENDING` and `run_after` has passed, or `RUNNING` with an expired lease. The claim sets `RUNNING`, the lease and
   increments `attempts`.
3. The stage runs with no engine transaction (it opens its own) and with the job's `trace_id` as the model trace. A
   virtual-thread heartbeat extends the lease every third of the lease time while the stage runs.
4. The result is written fenced by lease owner and attempt number: `DONE`/`SKIPPED` with a one-line `summary`, or on an
   exception back to `PENDING` with exponential backoff (`retry-backoff`, doubling) until `max-attempts`, then `FAILED`
   with `error`. A result from an execution whose lease was taken over matches no row and is discarded.
5. After every state change `JobEngine.refresh` recomputes `book.indexing_status` (`JobEngine.aggregate`): `FAILED` if any
   job failed, else `NO_TEXT_LAYER` if the extracted text has no text layer, else `PENDING` when nothing started,
   `AWAITING_BATCH`, `READY` when every registered stage finished, otherwise `RUNNING`. `READY` means the stages that
   exist have finished, not that the book is searchable. The refresh runs under a per-book advisory lock and writes
   through `catalog.IndexingProgress`, which also publishes `BookMetadataChanged` so the grid card follows.

## Restart and recovery

- Everything is in tables. A process that dies leaves `RUNNING` rows whose lease runs out (default 60 s); any worker then
  retakes them. A job that expired after its last allowed attempt is set `FAILED` by the next `runOne`.
- After startup `ProcessingStarter.enqueueAll` visits every catalog-ready book and creates the jobs it lacks. This covers
  books catalogued before the pipeline existed, a crash between the upload commit and the delivery of the event, and
  stages added to the application later (a new stage gets jobs for existing books; the book status returns to
  `RUNNING` until they finish).
- `POST /api/books/{id}/processing/retry` puts `FAILED` jobs back to `PENDING` with a fresh attempt budget. Nothing else
  re-runs a finished stage.

## The stage contract

A stage is a Spring bean implementing `Stage`: `key()`, `after()` (its predecessors, default none), `prepare`,
`runOnline`, and for batch mode `supportsBatch`, `toBatchRequests`, `applyBatchResults`. The engine currently runs every
stage through `prepare` + `runOnline`; a stage that does not support batch mode runs online in either indexing mode.

## Rules

- A stage MUST be idempotent: replace its output (delete and rewrite in one transaction), never append. Reason: a crash,
  a lost lease or a retry runs it again.
- A stage MUST keep memory bounded by a constant, not by the size of the book (stream pages, write in batches). Reason:
  books have up to 2,000 pages and 200 MB.
- A stage MUST NOT hold a database transaction for longer than its own output requires and MUST NOT rely on the engine
  for one. Reason: the engine runs it with no transaction open.
- Stage keys MUST match `[A-Z][A-Z0-9_]*`; the claim query inlines them. `StageKey` enforces this.
- Local stages MUST NOT call a model.
- The engine MUST NOT be started in a test context that does not drive it: tests set
  `personal-library.processing.workers-enabled=false` (`AbstractIntegrationTest`) and call `runUntilIdle()`.

## How to add a stage

1. Add a `StageKey` constant (or build the key in your module) and a `@Component` implementing `Stage` with
   `after()` naming its predecessors. No other file lists stages: `StageRegistry` collects the beans and fails the
   startup on a duplicate key, an unknown predecessor or a cycle.
2. Write its output in its own transaction, deleting the previous output of that book first.
3. Return `StageOutcome.done(summary)` (shown in the book page) or `StageOutcome.skipped(reason)`.
4. Add the display name to the UI's `features/processing/stages.ts`.
5. Existing books get the new job at the next start.

## Settings

`personal-library.processing.*` (`ProcessingProperties`): `workers-enabled` (true), `workers` (2), `poll-interval` (1 s),
`lease` (60 s), `max-attempts` (3), `retry-backoff` (5 s).
