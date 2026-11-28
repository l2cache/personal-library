# Readiness badge

What the badge on a book card and on the book page says about what the reader can do with the book. Code in
`src/shared/ReadinessBadge.tsx`; used by `features/library/LibraryGrid.tsx` and `features/book/BookPage.tsx`.

## Inputs

| Prop | Source | Meaning |
|---|---|---|
| `catalogReadyAt` | `BookCard` / `BookDetail` | Set once the book is catalogued; before it the badge says "Processing" |
| `indexingStatus` | same | `PENDING`, `RUNNING`, `AWAITING_BATCH` (badge "Catalogued · indexing pending (batch)", with the hint "Batch submitted <time> · N of M requests done" from the card's `batch`), `BATCH_INCOMPLETE` (orange badge "batch indexing needs your decision"), `READY`, `FAILED`, `NO_TEXT_LAYER` (every stage finished or failed) |
| `questions` | same, `{ space, readyAt, empty }` or null | Every passage of the book is embedded in the embedding space that questions are answered from; written by the service in the transaction that stores the last vector, cleared when new passages lack theirs |
| `detail` | the book page passes it | Shows "Embedded in <space> · <time>" below the badge |

## Rules

- **"Ready for questions" shows only when `indexingStatus` is `READY` and `questions` is set.** A book whose stages all
  finished but that has no readiness shows "Catalogued · indexed, not ready for questions" (yellow): the badge never
  claims more than the service stated.
- **`questions.empty`**: the book has a text layer but no passage to index (only contents or index sections, or blank text).
  The badge says "Catalogued · nothing to index" (gray) and no detail line; it is a final state, not a failure.
- While the book is processing (`PENDING`, `RUNNING`, ...) the processing text wins even if an older embedding exists:
  a book that is being re-chunked is not ready until the new passages are embedded.
- The grid refreshes with the processing panel (`isBookListKey`), so the badge changes without a reload.
- Tests: `ReadinessBadge.test.tsx`; Playwright `e2e/processing.spec.ts` (badge and detail line after processing).
