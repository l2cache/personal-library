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
- `StoredCriteria` (the stored value: raw JSON plus the parsed criteria, or the reason it cannot be read) and
  `CollectionJdbcConverters` (its `jsonb` converters, contributed to the registry in `shared`; see
  [../architecture/aggregates.md](../architecture/aggregates.md)). `CollectionState` (`OK`, `NEEDS_ATTENTION`, `UNREADABLE`).
- `web/CollectionController` - the endpoints; `CriteriaBody` is the JSON form of the criteria in requests and responses.
- `catalog/CatalogSearch` additions for collections: `existing(...)` (which referenced ids exist, one statement per kind),
  `danglingOf`, `bookIds`, `countOf`, `bookIdSelect` (the membership sub-select) and `cards(ids)`.
- Migration `V110_1__collections.sql` (`collection`, `collection_book`).
- Tests: `BookCollectionTest` (unit), `ManualCollectionsIT`, `SmartCollectionFollowsBooksIT`, `CollectionStatesIT`
  (states, repair, predicate, merge, ETag, strict requests), `CollectionListPerformanceIT` (5,000 books, 50 collections).

## Model

- **Manual**: `collection_book(collection_id, book_id, position, added_at)`. A book can be in any number of collections.
  Positions of one collection are `0..n-1` without gaps; `CollectionService` renumbers after every change and takes
  `OrganizationLock.lockCollection` first, so concurrent changes run one after the other. Deleting a book or a
  collection removes the rows (cascade); books are never deleted by collection changes.
- **Smart**: the `criteria` column (`jsonb`) holds the JSON form of `CatalogCriteria` (versioned, only non-empty
  components). Reading goes through the criteria's tolerant reader, so a row written by another writer (no version,
  unknown property) still loads; a row that cannot be read at all never throws from the converter
  (see States). Nothing about its books is stored: membership is the catalog search of the moment, so
  a new matching book appears, and an untagged one disappears, without the collection being touched.
- The kind never changes. Criteria belong to smart collections only (`COLLECTION_NOT_SMART` otherwise) and must filter
  something: criteria that match every book are `COLLECTION_INVALID`, because such a collection would silently be the
  whole library. Create and change also refuse criteria that name a tag, author or category that does not exist:
  `CRITERIA_REFERENCE_UNKNOWN` (400) with the ids in `authorIds`, `tagIds` and `categoryIds`.
- Only catalog-ready books can be added to a manual collection (`BOOK_NOT_CATALOGUED`, 409), so every member is listed
  and counted and positions are those of the listed order. `add` and `remove` take the collection lock before any
  existence check; an unknown book is `BOOK_NOT_FOUND`, never a database error.
- Merging a tag (renaming it onto an existing name) retargets saved criteria to the surviving tag, in the same
  request, so the collections keep following the books.
- Names are unique by their folded form (`TextFolding.key`, as for tags): `COLLECTION_EXISTS` (409). Name at most 100
  characters, description at most 500.

## States

`CollectionMembership.status` decides, in one place, what a collection is:

| State | When | Holds |
|---|---|---|
| `OK` | manual; or smart with every referenced tag, author and category existing | its books |
| `NEEDS_ATTENTION` | smart, and at least one referenced id no longer exists | nothing |
| `UNREADABLE` | smart, and the stored criteria cannot be read | nothing |

A saved smart collection never silently broadens. When a reference is gone the collection is empty (count 0, no books,
`bookIds` empty) and says exactly which ids are gone (`dangling`), instead of ignoring them and showing a bigger set. This
differs on purpose from the ad-hoc grid search, which ignores and reports unknown ids: a search is a question asked now
and the answer is labelled, a saved collection is something the owner relies on. It is repaired by one `PATCH` that
replaces the criteria (every reference then must exist), whether the owner picks a replacement or drops the criterion;
dropping the only criterion leaves nothing to filter by and is refused (`COLLECTION_INVALID`), so the owner deletes the
collection or edits the criteria.

**Unreadable.** A stored row such as `{"version":2,...}` (written by a newer version) or one that violates the limits
yields state `UNREADABLE`: it is listed, renamed and deleted like any collection, `criteria` is null, `problem` says why
and `rawCriteria` returns the stored text unchanged (a rename never touches it). Replacing the criteria stores a readable
value.

## The membership port (`CollectionMembership`)

The single answer to "which books are in this collection", for both kinds; other modules MUST use it and never read
`collection_book` or the criteria themselves.

| Method | Meaning |
|---|---|
| `status(collectionId)` | `Status(state, dangling)`; `holdsBooks()` is true only for `OK` |
| `dangling(collectionId)` | the `Dangling(authorIds, tagIds, categoryIds)` of a smart collection (empty for manual) |
| `count(collectionId)` | how many books it holds now (0 unless `OK`) |
| `page(collectionId, sort, cursor, limit)` | cards, one page at a time (`BookCardPage` with `dangling`); empty unless `OK` |
| `predicate(collectionId, bookIdColumn, paramPrefix)` | `Predicate(sql, params)`: `col IN (SELECT ...)` for `OK`, `FALSE` otherwise |
| `bookIds(collectionId)` | a bounded snapshot helper: every member (manual in the owner's order, smart newest first), empty unless `OK`; not for large libraries, compose `predicate` instead |

`predicate` lets another query scope itself to a collection in SQL, for both kinds. The SQL uses named parameters; the
ones of this fragment start with `paramPrefix`, so several predicates (and the caller's own parameters) can share one
statement; use a different prefix for each. `CollectionStatesIT` checks that the predicate and `page` select the same
books.

A smart collection is evaluated by `CatalogSearch` exactly like the library grid: only catalog-ready books, the same text
and filter semantics, and the same cursor binding (editing the criteria makes an old cursor `CURSOR_MISMATCH`). A manual
collection pages by position; its cursor is bound to the collection and `sort` is ignored.

## Cost of the list

`GET /api/collections` (the sidebar) resolves each collection once: criteria are parsed once, the referenced ids of all
smart collections are checked in one statement per kind, manual counts come from one grouped statement, and each smart
collection costs one count. On 5,000 catalog cards with 25 smart and 25 manual collections the list takes about 100 ms
(seven runs of 94 to 208 ms in `CollectionListPerformanceIT`).

## API

| Call | Notes |
|---|---|
| `GET /api/collections[?kind=]` | `{items}` by name, each with `state`, `bookCount` and `dangling` (evaluated now) |
| `POST /api/collections {name, description?, kind, criteria?}` | `201`; `criteria` required for `SMART`, forbidden for `MANUAL` |
| `GET/PATCH/DELETE /api/collections/{id}` | patch changes name, description, criteria (null leaves a field); responses carry `ETag: "<version>-<digest>"` (the digest covers state, book count and deleted references, which change without a new version, so a cached response is never served with an old count); `PATCH` honours `If-Match`, which compares the version part only (`412 COLLECTION_VERSION_CONFLICT`) |
| `GET /api/collections/{id}/books[?cursor=&limit=&sort=]` | `{items, nextCursor, dangling}`; `sort` only for smart collections |
| `PUT /api/collections/{id}/books/{bookId}` | add or move; optional body `{position}`, an integer (0 first, past the end last; `1.5` is `400`); idempotent; `409 COLLECTION_NOT_MANUAL` for smart |
| `DELETE /api/collections/{id}/books/{bookId}` | take the book out; answers the collection |
| `GET /api/books/{id}/collections` | the manual collections that hold the book |

Request bodies reject unknown properties (`400`). A collection response has `id`, `version`, `name`, `description`, `kind`,
`state`, `criteria`, `rawCriteria`, `problem`, `bookCount`, `dangling`, `createdAt`, `updatedAt`.

Errors: `COLLECTION_NOT_FOUND` (404), `COLLECTION_INVALID`, `CRITERIA_INVALID`, `CRITERIA_REFERENCE_UNKNOWN`, `CURSOR_INVALID`, `CURSOR_MISMATCH`,
`LIMIT_INVALID` (400), `COLLECTION_EXISTS`, `COLLECTION_NOT_MANUAL`, `COLLECTION_NOT_SMART`, `COLLECTION_CONFLICT`, `BOOK_NOT_CATALOGUED` (409),
`COLLECTION_VERSION_CONFLICT` (412),
`BOOK_NOT_FOUND` (404).

## Rules

- Smart membership MUST be evaluated through `CatalogSearch` (`CollectionMembership`), never copied into
  `collection_book`. Reason: a stored list would drift from the library.
- A new criterion in `CatalogCriteria` needs nothing here: collections store and evaluate whatever the value object
  carries. Reason: one concept, two uses.
- Request criteria are accepted as `CriteriaBody`, not as `CatalogCriteria` directly. Reason: validation errors of the
  value object then reach the client as `CRITERIA_INVALID` instead of a generic unreadable-body error.
