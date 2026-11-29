# Library grid

The library page: covers of catalog-ready books. Code in `src/features/library`, shared pieces in `src/shared`.

## Code locations

- `features/library/LibraryPage.tsx` - "Add book" button, search bar and filters ([search.md](search.md)), the results;
  `BookResults.tsx` - loading/error/empty states ("No books yet") and the grid; `LibraryGrid.tsx` - the cards;
  `useBooks.ts` - infinite query `['books', 'list', <criteria>]` (`GET /api/books?cursor=&limit=48&...`, pages of
  `{items, nextCursor}`).
- `shared/BookCover.tsx` - the cover image from `/api/books/{id}/cover?size=` (`thumb` in the grid, `full` on the
  book page; covers never change, so the browser caches them) or, when the service has no cover (`hasCover=false`), a placeholder showing the title.
- `shared/ReadinessBadge.tsx` - one text and colour per indexing status ("Catalogued · processing queued", "· processing",
  "Ready for questions", ..., see [book-processing.md](book-processing.md)), "Processing" when the book is not catalog-ready,
  plus "Not identified" (orange) when the model could not identify the book (`identificationState` `FALLBACK`). The list
  refreshes every 3 seconds while a listed book is `PENDING` or `RUNNING`, and every 30 seconds while one is `AWAITING_BATCH` (its card shows when the batch was submitted and "N of M requests done"); `BATCH_INCOMPLETE` waits for the owner and is not polled.
- Tests: `LibraryGrid.test.tsx`, `LibraryPage.test.tsx`; Playwright `e2e/catalog.spec.ts`.

## Behaviour

- The page shows what `GET /api/books` returns: the service lists only catalog-ready books, so there is no "processing"
  card; the badge handles the state anyway. It loads 48 books and a "Load more" button appears while the service reports a
  `nextCursor`; the pages are flattened into one grid.
- A card (`data-testid="book-card"`, grid `data-testid="book-grid"`) has the cover and the title (both link to
  `/books/:id`, the book page), the authors (`data-testid="book-authors"`, "Author unknown" when none), the readiness
  badge, the favourite star and the reading-status select ([organization.md](organization.md)) the "Collections" menu ([collections.md](collections.md)) and the links "Read" (`/books/:id/read`, see [reader.md](reader.md)) and "Download"
  (`/api/books/{id}/file?download=true`). The links carry `aria-label`s `Read <title>` / `Download <title>`.
- After an upload the dialog invalidates `['books']` (all cached lists), so the new card appears without a reload.

- Selection mode: "Select books" in the page header puts a checkbox on every card (`LibraryGrid` prop `selection`, passed
  through `BookResults`); "Ask about these books (n)" opens `/conversations/new?books=<id>&books=<id>`, where the
  composer's scope is Selected books with those books (see [conversations.md](conversations.md)). The choice is kept
  while the search or the filters change and is dropped when the mode is left.

## Rules

- Anything that lists books MUST use `BookCard` (the grid line) from `api/client.ts`; the full `BookDetail` is only for
  the book page and the reader.
- A spec or test that looks for a book MUST find its card by the unique title (under the stub model profile the title of
  a book uploaded without metadata is its file name without `.pdf`), never by position or count.
