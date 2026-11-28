# Reading state

Favourite flag and reading status of a book. Module `organization`.

## Code locations

- `organization/ReadingState` (aggregate root keyed by the book id, table `reading_state`),
  `internal/ReadingStateRepository`, `ReadingStateService`, `web/BookOrganizationController`.
- `catalog/ReadingStatus` - the enum (`UNREAD`, `WANT_TO_READ`, `READING`, `FINISHED`, `ABANDONED`). It lives in
  `catalog` because the search criteria and the `book_card` columns use it and `organization` may depend on `catalog`
  but not the other way round.
- Tests: `TagsAndCategoriesIT` (`readingStateDefaultsAndPartialUpdates`).

## Behaviour

- A book without a `reading_state` row is `UNREAD` and not a favourite; the row is created by the first change.
- `GET /api/books/{id}/reading-state`; `PUT` with `{favorite?, readingStatus?}` changes the given parts only
  (a null or absent part stays). Unknown book: `404 BOOK_NOT_FOUND`; unknown status: `400`; a concurrent first write:
  `409 READING_STATE_CONFLICT`.
- Every change refreshes the `favorite` and `reading_status` columns of the book's `book_card`
  (`CardFacetProjector`), which is what the catalog search filters on.
- Reading state is separate from the `Book` aggregate on purpose: changing it does not change the book's version
  (`ETag`), so a favourite toggle never makes a metadata edit fail with `412`.
