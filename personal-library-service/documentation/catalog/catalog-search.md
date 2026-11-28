# Catalog search

`GET /api/books` over the `book_card` read model, and browse by author. Module `catalog`.

## Code locations

- `catalog/CatalogCriteria` - the criteria value object; `CatalogCriteriaSql` - criteria to SQL condition;
  `CatalogSearch` - the query (keyset pages, count); `CatalogSort`.
- `catalog/BookCardProjector` (catalog columns of `book_card`), `BookCardFacets` and `BookCardRefreshed` (columns that
  other modules contribute), `SqlArrays` (array literals).
- `catalog/AuthorBrowse`, `web/AuthorController` (`GET /api/authors[/{id}]`), `web/BookController.list`.
- Migration `V100_1__organization_and_catalog_search.sql`.
- Tests: `CatalogCriteriaSqlTest` (unit), `CatalogSearchIT`, `AuthorBrowseIT`.

## Criteria

`CatalogCriteria` is the one description of "which books". `GET /api/books` builds it from query parameters; a smart
collection stores its JSON form (Jackson: only non-empty components, sets sorted, so equal criteria serialise equally).
`CatalogSearch.search(criteria, sort, cursor, limit)` and `count(criteria)` are the entry points for any module.

| Component (parameter) | Meaning |
|---|---|
| `text` (`q`) | words and word beginnings of title, subtitle and authors, accents and case ignored, all words required; a title that is nearly the text or a word run of title or authors that is nearly the text also matches (typos) |
| `authorIds` (`author`), `categoryIds` (`category`), `readingStatuses` (`readingStatus`), `languages` (`language`), `indexingStatuses` (`indexingStatus`) | any of the values; `languages` are primary subtags, `en` matches `en-GB` |
| `tagIds` (`tag`) | all of the tags (tags the owner removed do not count) |
| `categoryIds` | a category also matches its subcategories (the card stores ancestors) |
| `favorite` | true only favourites, false only the others |
| `yearFrom`, `yearTo` (same names) | publication year range |

An empty component does not filter. Invalid criteria (too long text, bad language code, `yearFrom` after `yearTo`, more
than 50 values) are `400 CRITERIA_INVALID`. `indexingStatuses` is the readiness filter: it matches the book's indexing
status.

## Sorting and paging

- `sort`: `RELEVANCE` (default with `q`, `400 SORT_INVALID` without it), `ADDED` (newest first, default without `q`),
  `TITLE` (alphabetical). Every order ends in the book id; the cursor holds the order and its key
  (`created_at`, the folded title, or the relevance score) plus the id, so pages are stable, cost the same on every
  page and cannot be used with another order (`400 CURSOR_INVALID`). `limit` 1 to 200 (default 48).
- Relevance = twice the full-text rank plus the best trigram similarity of the text to title or authors.

## The `book_card` table

One row per catalog-ready book, written in the transaction that changes the book.

- Catalog columns (`BookCardProjector`, on `BookMetadataChanged`): title, subtitle, authors and `author_ids`, language,
  year, status, cover flag, and the search columns `title_search` and `authors_search` (lower case, unaccented),
  `search_tsv` (`simple` configuration, title weight A, authors B, subtitle C; no stemming, so every language works and
  prefixes are searched).
- Facet columns (`BookCardFacets.write`, called by `organization`): `favorite`, `reading_status`, `tag_ids`,
  `category_ids`. The projector does not touch them on update; after writing a card it publishes `BookCardRefreshed`,
  and `organization` fills the facets in the same transaction, so a card is never visible without them.
- Indexes: GIN on `search_tsv`, trigram GIN on `title_search` and `authors_search`, GIN on the three id arrays, btree
  for the three sort orders. Array parameters are bound as text literals and cast (`CAST(:p AS uuid[])`).

## Browse by author

`GET /api/authors[?q=&cursor=&limit=]`: authors of catalog-ready books with `bookCount`, by sort name ("Evans, Eric"),
keyset-paged (limit 1 to 500, default 100); `q` matches a part of the normalised name. `GET /api/authors/{id}`:
`404 AUTHOR_NOT_FOUND` also for an author without catalog-ready books. The books of an author are
`GET /api/books?author={id}`.

## Rules

- All SQL built from criteria MUST stay in `CatalogCriteriaSql`, with user values only as bound parameters. Reason: one
  place to review for injection and to keep smart collections and the grid identical.
- A new criterion needs a `book_card` column (written by the projector or by a facet writer), an index, a component in
  `CatalogCriteria`, a clause in `CatalogCriteriaSql` and a parameter in `BookController.list`.
- Search MUST read `book_card` only, never `book`. Reason: the card is the indexed read model and holds exactly the
  catalog-ready books.
