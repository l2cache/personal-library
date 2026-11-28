# Book processing

The "Processing" panel of the book page and the readiness badge that follows processing. Code in
`src/features/processing` and `src/shared/ReadinessBadge.tsx`.

## Code locations

- `bookPageSection.tsx` - contributes the panel to the book page (area `body`, registered in
  `features/book/bookPageSections.ts`, see [book-page.md](book-page.md)).
- `ProcessingPanel.tsx` - the stage table; `useProcessing.ts` - `useProcessing` (query
  `['books', bookId, 'processing']`, `GET /api/books/{id}/processing`) and `useRetryProcessing`
  (`POST .../processing/retry`); `stages.ts` - display names, status text and colours, durations.
- `shared/ReadinessBadge.tsx` - one text per `indexingStatus`.
- Tests: `ProcessingPanel.test.tsx`; Playwright `e2e/processing.spec.ts`.

## Behaviour

- The panel lists the stages in pipeline order with a status badge (Waiting, Running with a spinner, Done, Failed,
  Skipped), what the stage found (its summary, or the error of a failed attempt) and how long it took. The header shows
  "n of m stages finished".
- It polls every 2 seconds until the book's status is `READY`, `FAILED` or `NO_TEXT_LAYER`. Whenever the status changes it
  refreshes the cached book, the library list and the page labels, so the badge on the page and in the grid and the
  reader's printed page numbers follow without a reload.
- `NO_TEXT_LAYER` shows an orange explanation (the PDF is a scan). A failed stage shows "Retry failed stages".
- The badge texts: "Catalogued · indexing pending" (`PENDING`), "· processing" (`RUNNING`), "· awaiting batch",
  "· processed" (`READY`), "· processing failed", "· no text layer". The library list refreshes every 3 seconds while a
  listed book is `PENDING` or `RUNNING` (`features/library/useBooks.ts`).

## Rules

- A new stage MUST get a display name in `stages.ts`; an unknown stage is shown by its key.
- The panel MUST NOT assume a fixed stage list: it renders whatever the service returns.
