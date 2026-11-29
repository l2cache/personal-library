# Book processing

The "Processing" panel of the book page and the readiness badge that follows processing. Code in
`src/features/processing` and `src/shared/ReadinessBadge.tsx`.

## Code locations

- `bookPageSection.tsx` - contributes the panel to the book page (area `body`, registered in
  `features/book/bookPageSections.ts`, see [book-page.md](book-page.md)).
- `ProcessingPanel.tsx` - the stage table; `useProcessing.ts` - `useProcessing` (query
  `queryKeys.bookProcessing(bookId)`, `GET /api/books/{id}/processing`) and `useRetryProcessing`
  (`POST .../processing/retry`) and `useSwitchIndexingMode` (`POST /api/books/{id}/indexing`); `stages.ts` - display names,
  status text and colours, durations, `batchText` (the pending-batch sentence).
- `shared/ReadinessBadge.tsx` - one text per `indexingStatus`; `shared/queryKeys.ts` - the query keys of server data and
  `isBookListKey`, used wherever one feature refreshes another's data.
- Tests: `ProcessingPanel.test.tsx`; Playwright `e2e/processing.spec.ts`, `e2e/batch-indexing.spec.ts`.

## Behaviour

- The panel lists the stages in pipeline order with a status badge (Waiting, Running with a spinner, Done, Failed,
  Skipped), what the stage found (its summary, or the error of a failed attempt) and how long it took. The header shows
  "n of m stages finished".
- It polls every 2 seconds until the book's status is `READY`, `FAILED` or `NO_TEXT_LAYER` (the service reports these only
  when every stage finished or failed), and every 30 seconds while the status is `AWAITING_BATCH`; it stops at `BATCH_INCOMPLETE`, which waits for the owner. A stage in that state shows its summary and two buttons: "Try the batch again" (the retry mutation) and "Finish with synchronous indexing (full price)" (`POST /indexing` with `SYNC`). Whenever the status
  changes it refreshes the cached book (`queryKeys.book`), every library list (`isBookListKey`), the page labels and the
  sections, so
  the badge on the page and in the grid, the reader's printed page numbers and its contents follow without a reload.
- Under the header a line shows "Indexing: batch | synchronous" (`indexing-mode-value`) and, until the book is finished, a
  button that switches it ("Switch to synchronous indexing" / "Switch to batch indexing", `switch-indexing-mode`; it sends
  the new mode and replaces the cached processing state with the answer, then refreshes the book and the library lists).
  For a batch book that is not finished a short note explains the trade-off: cheaper, up to a day, reading and download work
  meanwhile, switching reuses the answers already received.
- A stage waiting for a vendor batch shows status "Awaiting batch" and, in blue (`stage-batch`), "Indexing pending: batch
  submitted <time> at <vendor>, N of M requests done" with ", k to be asked again" when requests failed; an orange line
  (`stage-batch-detail`) shows the service's `detail` (a failing status check, a submit that is not yet confirmed). The
  waiting uses no attempts and does not show as failed; the book becomes ready without any action.
- `NO_TEXT_LAYER` shows an orange explanation (the PDF is a scan). A failed stage shows "Retry failed stages". A stage
  that ended with a fallback result because a vendor call failed (`degradedReason`) shows an orange "Done, degraded"
  badge and the reason under its summary, still counts as finished, and shows "Retry degraded stages" (the same retry
  request) when no stage failed.
- The badge texts say what is true ([../shared/readiness.md](../shared/readiness.md)): "Catalogued · processing queued"
  (`PENDING`), "· processing" (`RUNNING`), "· indexing pending (batch)", "Ready for questions" (`READY` and every passage
  embedded), "· indexed, not ready for questions" (`READY` without readiness), "· processing failed", "· no text layer". A
  stage behind a failed one shows "Waiting for a failed stage". The library list refreshes every 3 seconds while a
  listed book is `PENDING` or `RUNNING` (`features/library/useBooks.ts`).
- The stages "Passages" (`CHUNK`: "n chunks, about t tokens; k kept, n new, r removed") and "Embeddings" (`EMBED`:
  "n of m chunks embedded in vendor/model (d dimensions): r requests, t tokens", or "no embedding request" when nothing
  was missing) show their summaries like every stage.

## Rules

- A new stage MUST get a display name in `stages.ts`; an unknown stage is shown by its key.
- The panel MUST NOT assume a fixed stage list: it renders whatever the service returns.

## Enrichment stages (CLASSIFY)

- A stage with `enrichment: true` (CLASSIFY, shown as "Tags and categories", and SUMMARIZE, shown as "Summaries") is not part of the book's `indexingStatus`
  and does not hold up "Ready for questions"; the panel marks it "does not hold up questions".
- Polling stops when the status is settled **and** no enrichment stage is `PENDING`, `RUNNING` or `AWAITING_BATCH`
  (30 s while all of them await a batch). Reason: the tags arrive after the book is ready.
- Polling also stops whenever nothing can move without the owner: every unfinished stage is blocked by a `FAILED` or
  `BATCH_INCOMPLETE` stage or carries `waitingForOwner` (CLASSIFY queued behind an undecided batch; the panel says
  "Waiting for your decision on the batch indexing above"). Reason: nothing changes until the owner acts, and their
  action refetches.
- In BATCH mode the CLASSIFY row says "Tag and category decisions run online (about 4 small calls)".
