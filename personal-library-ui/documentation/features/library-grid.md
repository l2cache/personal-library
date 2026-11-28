# Library grid

The library page: covers of catalog-ready books. Code in `src/features/library`, shared pieces in `src/shared`.

## Code locations

- `features/library/LibraryPage.tsx` - "Add book" button, loading/error/empty states ("No books yet"), the grid;
  `LibraryGrid.tsx` - the cards; `useBooks.ts` - query `['books']` (`GET /api/books`).
- `shared/BookCover.tsx` - the cover image from `/api/books/{id}/cover?size=` (`thumbnail` in the grid, `cover` on the
  book page) or, when the service has no cover (`hasCover=false`), a placeholder showing the title.
- `shared/ReadinessBadge.tsx` - "Catalogued · indexing pending" (yellow) for a catalogued book whose indexing status is
  `PENDING`, "Processing" when it is not catalog-ready.
- Tests: `LibraryGrid.test.tsx`, `LibraryPage.test.tsx`; Playwright `e2e/catalog.spec.ts`.

## Behaviour

- The page shows what `GET /api/books` returns: the service lists only catalog-ready books, so there is no "processing"
  card; the badge handles the state anyway.
- A card (`data-testid="book-card"`, grid `data-testid="book-grid"`) has the cover and the title (both link to
  `/books/:id`, the book page), the authors (`data-testid="book-authors"`, "Author unknown" when none), the readiness
  badge and the links "Read" (`/books/:id/read`, see [reader.md](reader.md)) and "Download"
  (`/api/books/{id}/file?download=true`). The links carry `aria-label`s `Read <title>` / `Download <title>`.
- After an upload the dialog invalidates `['books']`, so the new card appears without a reload.

## Rules

- Anything that lists books MUST use `BookCard` (the grid line) from `api/client.ts`; the full `BookDetail` is only for
  the book page and the reader.
- A spec or test that looks for a book MUST find its card by the unique title (under the stub model profile the title of
  a book uploaded without metadata is its file name without `.pdf`), never by position or count.
