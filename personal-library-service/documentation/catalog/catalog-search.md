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

`CatalogCriteria` is the one description of "which books", a serialisable value object. `GET /api/books` builds it from
query parameters; its JSON form (only non-empty components, sets sorted, so equal criteria serialise equally) carries a
`version` (currently 1). The reader is tolerant: unknown properties and null set elements are ignored, a missing
version is the current one, and a newer version is `400 CRITERIA_INVALID`. Control characters are removed from `text`.
`CatalogSearch.search(criteria, sort, cursor, limit)`, `count(criteria)`, `bookIds(criteria)` (every matching id, newest first) and `cards(ids)` (cards in the order given) are the entry points for any module; smart collections ([../organization/collections.md](../organization/collections.md)) store criteria and evaluate them through them.

**Dangling ids.** Ids of authors, tags or categories that no longer exist are dropped before evaluation, in `search`
and `count` alike (`CatalogSearch.resolve`; tags and categories are checked through the `CriteriaReferences` interface
that `organization` implements). The page response lists them as `dangling{authorIds,tagIds,categoryIds}`, so a client
can tell the owner that part of a bookmarked search is gone instead of silently returning nothing. A saved smart collection
does the opposite on purpose: any dangling reference makes it hold nothing (see [../organization/collections.md](../organization/collections.md)),
because a saved collection must never silently widen. `CatalogSearch.existing`, `danglingOf`, `countOf` and `bookIdSelect`
serve that evaluation in batches.

| Component (parameter) | Meaning |
|---|---|
| `text` (`q`) | see "Text search" below |
| `authorIds` (`author`), `categoryIds` (`category`), `readingStatuses` (`readingStatus`), `languages` (`language`), `indexingStatuses` (`indexingStatus`) | any of the values; `languages` are primary subtags, `en` matches `en-GB` |
| `tagIds` (`tag`) | all of the tags (tags the owner removed do not count) |
| `categoryIds` | a category also matches its subcategories (the card stores ancestors) |
| `favorite` | true only favourites, false only the others |
| `yearFrom`, `yearTo` (same names) | publication year range |

An empty component does not filter. Invalid criteria (too long text, bad language code, `yearFrom` after `yearTo`, more
than 50 values) are `400 CRITERIA_INVALID`. `indexingStatuses` is the readiness filter: it matches the book's indexing
status.

## Sorting and paging

- `sort`: `RELEVANCE` (default with effective text), `ADDED` (newest first, default without), `TITLE` (alphabetical).
  `RELEVANCE` without effective text (see below) falls back to `ADDED`. Every order ends in the book id; the cursor holds
  the order, its key (`created_at`, the folded title, or the relevance score), the id and a fingerprint of the
  criteria. Pages are stable and cost the same on every page. A cursor used with another sort or other criteria is
  `400 CURSOR_MISMATCH`; a damaged one is `400 CURSOR_INVALID`. `limit` 1 to 200 (default 48).
- Invalid request parameters, including malformed UTF-8 in a query string, are `400` (`PARAMETER_INVALID`).
- Relevance = twice the full-text rank plus the best trigram similarity of the text to title or authors.

## Text search

`CatalogCriteriaSql.parse` splits the text into *words* (runs of letters, marks and digits in any script) and *literals*
(a term containing `+ # @ &` or starting with `.`: `C++`, `C#`, `.NET`, `F#`). Text with no word character and no
literal is no text filter, for every sort.

- Words are passed through `plainto_tsquery('simple', ...)` and rewritten into prefix terms, so no input can produce a
  tsquery syntax error. A book matches when the words match `search_tsv` (all words required), or the words are close
  to the title or to the authors (trigram `word_similarity` of at least 0.7, typos).
- A literal matches `book_card.symbol_terms` exactly (a text array filled by the SQL function
  `book_card_symbol_terms`, used by the projector and the backfill) with a GIN index; there is no fuzzy branch.
- Relevance = twice the full-text rank plus the best trigram similarity of the text to title or authors.
- Language tags are stored with `-` (`pt-BR`); the `language` filter compares primary subtags.
- Evidence: `CatalogSearchPlanIT` copies 25,000 varied cards, analyses them and asserts that every search plan
  uses bitmap index scans and no sequential scan (about 13 ms for a two-word search, under 1 ms for `c++`, 57 ms for
  a word in a quarter of the rows). The whole-title trigram branch was dropped because it forced slower plans.
- Hostile input (operators, quotes, modifier letters such as U+02BC, NUL, emoji, combining marks, Hindi, Arabic and Thai
  text) is covered by `CatalogSearchRobustnessIT`.

## The `book_card` table

One row per catalog-ready book, written in the transaction that changes the book.

- Catalog columns (`BookCardProjector`, on `BookMetadataChanged`): title, subtitle, authors and `author_ids`, language,
  year, status, cover flag, and the search columns `title_search` and `authors_search` (lower case, unaccented),
  `search_tsv` (`simple` configuration, title weight A, authors B, subtitle C; no stemming, so every language works and
  prefixes are searched).
- Readiness columns `questions_ready_at` and `questions_space`: the book can be used for questions in that embedding
  space. Written by `IndexingProgress.setQuestionReadiness` (called by `processing` in the transaction that stores the last
  vector; null clears it) together with `book_question_readiness`, and copied by the projector from that table when the
  card is written; the card, `GET /api/books` and `GET /api/books/{id}` show it as `questions {space, readyAt}`. See
  [../processing/embedding-spaces.md](../processing/embedding-spaces.md).
- Facet columns (`BookCardFacets.write`, called by `organization`): `favorite`, `reading_status`, `tag_ids`,
  `category_ids`. The projector's upsert never writes them. It publishes `BookCardRefreshed` only when the card is
  created (`RETURNING xmax = 0`), and `organization` fills the facets in the same transaction, so a card is never
  visible without them; a metadata change of an existing card does not refresh facets.
- Facets can be rebuilt from the source tables, idempotently, for all books or one: `CardFacetProjector.rebuildAll()` /
  `rebuild(bookId)`, used by the migration backfill and exposed as `POST /api/maintenance/card-facets[?bookId=]`
  (returns `{rebuilt}`). `FacetConsistency` compares every card with the tables after each integration test.
- Indexes: GIN on `search_tsv`, trigram GIN on `title_search` and `authors_search`, GIN on the three id arrays, btree
  for the three sort orders. Array parameters are bound as text literals and cast (`CAST(:p AS uuid[])`).

## Browse by author

`GET /api/authors[?q=&cursor=&limit=]`: authors of catalog-ready books with `bookCount`, by sort name ("Evans, Eric"),
keyset-paged (limit 1 to 500, default 100); `q` matches a part of the normalised name; `id` (repeatable, at most 50)
returns just those authors, to label ids that are already in use. `GET /api/authors/{id}`:
`404 AUTHOR_NOT_FOUND` also for an author without catalog-ready books. The books of an author are
`GET /api/books?author={id}`.

## Rules

- All SQL built from criteria MUST stay in `CatalogCriteriaSql`, with user values only as bound parameters. Reason: one
  place to review for injection and to keep every consumer of the criteria identical.
- A new criterion needs a `book_card` column (written by the projector or by a facet writer), an index, a component in
  `CatalogCriteria`, a clause in `CatalogCriteriaSql` and a parameter in `BookController.list`.
- Search MUST read `book_card` only, never `book`. Reason: the card is the indexed read model and holds exactly the
  catalog-ready books.
