# Library search, filters and authors

Searching and filtering the catalog, and browsing by author. Code in `src/features/library`.

## Code locations

- `criteria.ts` - `Criteria` (the UI form of the service's `CatalogCriteria`), `criteriaParams` / `criteriaFromParams`
  (conversion to and from query parameters), `filterCount`, `isEmptyCriteria`.
- `LibraryPage.tsx` - search bar ("Search books"), "Filters (n)" drawer, "Clear"; `CriteriaEditor.tsx` - the filter
  fields; `BookResults.tsx` - the grid with loading, error and empty states and "Load more"; `useBooks.ts` - the
  infinite query `['books', 'list', <params>]`.
- `AuthorsPage.tsx` - `/authors` (list with counts, "Find an author") and `/authors/:authorId` (the author's books).
- Tests: `CriteriaEditor.test.tsx`, `LibraryPage.test.tsx`; Playwright `e2e/organize.spec.ts`.

## Behaviour

- The criteria live in the address bar as the query parameters of `GET /api/books` (`q`, `tag`, `category`, `author`,
  `readingStatus`, `favorite`, `language`, `yearFrom`, `yearTo`, `indexingStatus`), so a search can be bookmarked and the
  back button works. The page reads them with `useSearchParams`; changes replace the history entry.
- The search text is sent 300 ms after typing stops. Results are ordered by relevance with a text, newest first
  without. No match shows "No books match"; an empty library still shows "No books yet".
- The drawer edits tags (a book needs all), categories (any; a category includes its subcategories), authors, reading
  status, favourites, languages, publication years and indexing. "Clear filters" keeps the text; the button next to the
  filters clears everything. The button label counts the active filters.
- `/authors` lists authors by surname with their book counts and a "Load more" button; an author links to
  `/authors/:authorId`, which shows the author's books with the grid component of the library.

## Rules

- A new filter MUST be added to `Criteria`, `criteriaParams`, `criteriaFromParams`, `filterCount` and
  `CriteriaEditor` together. Reason: the address bar is the only place the criteria are stored.
- Anything that lists books MUST use `BookResults` (or `useBooks`) so favourites and statuses stay in sync.
