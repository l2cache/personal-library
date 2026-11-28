# Collections and smart collections

Named groups of books. A **manual** collection is the owner's ordered list; a **smart** collection stores catalog
criteria and holds no books. Module `organization`; aggregate conventions are in
[../architecture/aggregates.md](../architecture/aggregates.md), the criteria in
[../catalog/catalog-search.md](../catalog/catalog-search.md).

## Code locations

- `organization/BookCollection` (table `collection`, aggregate root: kind, name, folded name, description, criteria),
  `CollectionKind` (`MANUAL`, `SMART`), `internal/CollectionRepository`.
- `CollectionService` - create, change, delete, and the membership edits of manual collections.
- `CollectionMembership` - the public read port: which books a collection holds (see below).
- `CriteriaJsonConverters` - the Spring Data JDBC converters that store `CatalogCriteria` as `jsonb`.
- `web/CollectionController` - the endpoints; `CriteriaBody` is the JSON form of the criteria in requests and responses.
- `catalog/CatalogSearch.bookIds(criteria)` and `cards(ids)` - the two additions the collections need from the catalog.
- Migration `V110_1__collections.sql` (`collection`, `collection_book`).
- Tests: `BookCollectionTest` (unit), `ManualCollectionsIT`, `SmartCollectionFollowsBooksIT`.

## Model

- **Manual**: `collection_book(collection_id, book_id, position, added_at)`. A book can be in any number of collections.
  Positions of one collection are `0..n-1` without gaps; `CollectionService` renumbers after every change and takes
  `OrganizationLock.lockCollection` first, so concurrent changes run one after the other. Deleting a book or a
  collection removes the rows (cascade); books are never deleted by collection changes.
- **Smart**: the `criteria` column (`jsonb`) holds the JSON form of `CatalogCriteria` (versioned, only non-empty
  components). Reading goes through the criteria's tolerant reader, so a row written by another writer (no version,
  unknown property) still loads. Nothing about its books is stored: membership is the catalog search of the moment, so
  a new matching book appears, and an untagged one disappears, without the collection being touched.
- The kind never changes. Criteria belong to smart collections only (`COLLECTION_NOT_SMART` otherwise) and must filter
  something: criteria that match every book are `COLLECTION_INVALID`, because such a collection would silently be the
  whole library.
- Names are unique by their folded form (`TextFolding.key`, as for tags): `COLLECTION_EXISTS` (409). Name at most 100
  characters, description at most 500.

## The membership port (`CollectionMembership`)

The single answer to "which books are in this collection", for both kinds; other modules MUST use it and never read
`collection_book` or the criteria themselves.

| Method | Meaning |
|---|---|
| `bookIds(collectionId)` | every member: a manual collection in the owner's order, a smart one newest first |
| `count(collectionId)` | how many books it holds now |
| `page(collectionId, sort, cursor, limit)` | cards, one page at a time (`CatalogSearch.BookCardPage`, with `dangling`) |
| `dangling(collectionId)` | references of a smart collection's criteria that no longer exist (empty for manual) |

A smart collection is evaluated by `CatalogSearch` exactly like the library grid, so the same rules apply: only
catalog-ready books, the same text and filter semantics, and the same cursor binding (editing the criteria makes an old
cursor `CURSOR_MISMATCH`). A manual collection pages by position; its cursor is bound to the collection and `sort` is
ignored. A manual member that is not catalog-ready is not listed or counted.

## Dangling references

Ids of tags, authors or categories in a smart collection's criteria can disappear. The collection is evaluated as the
grid evaluates a search: dangling ids are ignored (so removing the only tag filter would broaden the result). They are
never hidden: `CollectionResponse.dangling` and `CollectionBooksResponse.dangling` list them, the stored criteria keep
them until the owner edits the criteria (`PATCH`), and a clean-up that would leave no criterion is refused.

## API

| Call | Notes |
|---|---|
| `GET /api/collections[?kind=]` | `{items}` by name, each with `bookCount` and `dangling` (evaluated now) |
| `POST /api/collections {name, description?, kind, criteria?}` | `201`; `criteria` required for `SMART`, forbidden for `MANUAL` |
| `GET/PATCH/DELETE /api/collections/{id}` | patch changes name, description, criteria (null leaves a field) |
| `GET /api/collections/{id}/books[?cursor=&limit=&sort=]` | `{items, nextCursor, dangling}`; `sort` only for smart collections |
| `PUT /api/collections/{id}/books/{bookId}` | add or move; optional body `{position}` (0 first, past the end last); idempotent; `409 COLLECTION_NOT_MANUAL` for smart |
| `DELETE /api/collections/{id}/books/{bookId}` | take the book out; answers the collection |
| `GET /api/books/{id}/collections` | the manual collections that hold the book |

Errors: `COLLECTION_NOT_FOUND` (404), `COLLECTION_INVALID`, `CRITERIA_INVALID`, `CURSOR_INVALID`, `CURSOR_MISMATCH`,
`LIMIT_INVALID` (400), `COLLECTION_EXISTS`, `COLLECTION_NOT_MANUAL`, `COLLECTION_NOT_SMART`, `COLLECTION_CONFLICT` (409),
`BOOK_NOT_FOUND` (404).

## Rules

- Smart membership MUST be evaluated through `CatalogSearch` (`CollectionMembership`), never copied into
  `collection_book`. Reason: a stored list would drift from the library.
- A new criterion in `CatalogCriteria` needs nothing here: collections store and evaluate whatever the value object
  carries. Reason: one concept, two uses.
- Request criteria are accepted as `CriteriaBody`, not as `CatalogCriteria` directly. Reason: validation errors of the
  value object then reach the client as `CRITERIA_INVALID` instead of a generic unreadable-body error.
