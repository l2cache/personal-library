# Library search, filters and authors

Searching and filtering the catalog, and browsing by author. Code in `src/features/library`.

## Code locations

- `criteria.ts` - `Criteria` (the UI form of the service's `CatalogCriteria`), `criteriaParams` / `criteriaFromParams`
  (conversion to and from query parameters), `filterCount`, `isEmptyCriteria`.
- `LibraryPage.tsx` - search bar ("Search books"), "Filters (n)" drawer, "Clear"; `CriteriaEditor.tsx` - the filter
  fields; `AsyncMultiSelect.tsx` - the tag and author filters (`TagSelect`, `AuthorSelect`); `BookResults.tsx` - the grid with loading, error and empty states and "Load more"; `useBooks.ts` - the
  infinite query `['books', 'list', <params>]`.
- `AuthorsPage.tsx` - `/authors` (list with counts, "Find an author") and `/authors/:authorId` (the author's books).
- Tests: `CriteriaEditor.test.tsx`, `LibraryPage.test.tsx`; Playwright `e2e/organize.spec.ts`.

## Behaviour

- The criteria live in the address bar as the query parameters of `GET /api/books` (`q`, `tag`, `category`, `author`,
  `readingStatus`, `favorite`, `language`, `yearFrom`, `yearTo`, `indexingStatus`), so a search can be bookmarked and the
  back button returns to the previous search. The page reads them with `useSearchParams`; every change of a filter (and
  Clear) pushes a history entry, while typing in the search bar replaces the current entry, so a sentence leaves one
  entry.
- The search text is sent 300 ms after typing stops. Results are ordered by relevance with a text, newest first
  without. No match shows "No books match"; an empty library still shows "No books yet".
- The tag and author filters are searchable selects: the options come from `GET /api/tags?q=` and
  `GET /api/authors?q=` (debounced, cursor-paged with a "More tags" / "More authors" button), so any number of tags
  and authors can be found. The names of ids already in the address bar are resolved with `?id=` requests; an id that
  no longer exists is shown as "Deleted or unknown" and can be removed.
- When the service reports `dangling` ids (deleted tags, authors or categories), the results show a notice with
  "Remove from search".
- The drawer edits tags (a book needs all), categories (any; a category includes its subcategories), authors, reading
  status, favourites, languages, publication years and processing (options: Processing queued, Processing, Waiting for model
  batch, Text extracted, Processing failed, No text layer; `INDEXING_STATUS_LABELS`). "Clear filters" keeps the text; the button next to the
  filters clears everything. The button label counts the active filters.
- `/authors` lists authors by surname with their book counts and a "Load more" button; an author links to
  `/authors/:authorId`, which shows the author's books with the grid component of the library.

## Rules

- A new filter MUST be added to `Criteria`, `criteriaParams`, `criteriaFromParams`, `filterCount` and
  `CriteriaEditor` together. Reason: the address bar is the only place the criteria are stored.
- Anything that lists books MUST use `BookResults` (or `useBooks`) so favourites and statuses stay in sync.
