# Tags and categories

The owner's vocabulary for the library: flat tags and a two-level subject taxonomy. Both can be attached by the owner or
by another module on behalf of a model (`source` `USER` or `MODEL`). Module `organization`; conventions for aggregates
are in [../architecture/aggregates.md](../architecture/aggregates.md).

## Code locations

- `organization/Tag` (table `tag`, aggregate root), `TagService` (vocabulary: paged list, by ids, rename with merge),
  `TagDirectory` (package-private find-or-create by normalised name, ordered upsert), `TagMerge` (moves the rows of one
  tag to another; used by rename and by the normalisation migration).
- `BookTag`, `TagSource`, `BookTags` (immutable aggregate: the rules for one book's tags, pure logic), `BookTagging`
  (loads the aggregate, writes the difference to `book_tag`).
- `Category`, `CategoryTree` (taxonomy rules over a snapshot), `CategoryService` (CRUD, move, shift, categories of a
  book, table `book_category`), `BookCategory`, `BookCategories` (immutable aggregate, same shape as `BookTags`).
- `OrganizationLock` - per-book advisory lock; `CardFacetProjector` - writes the organization columns of `book_card`
  (see [../catalog/catalog-search.md](../catalog/catalog-search.md)); `OrganizationCriteriaReferences` - answers the
  catalog's question which tag and category ids exist.
- `shared/TextFolding` - the one text normalisation (see below).
- `organization/web/TagController`, `CategoryController`, `BookOrganizationController`, `MaintenanceController`.
- Migrations `V100_1__organization_and_catalog_search.sql` and the Java migration
  `db.migration.V100_2__Renormalize_tags_and_rebuild_card_facets`.
- Tests: `BookTagsTest`, `CategoryDepthTest` (unit); `TagsAndCategoriesIT`, `TagVocabularyIT`, `CardFacetsIT`, `SuggestedShelvesIT`.

## Tags

- A tag is a flat label identified by `normalized_name` (unique). `TextFolding.key` builds it: Unicode NFKC, lower case,
  whitespace collapsed, and accents removed for Latin, Greek and Cyrillic letters only (so `Café` and `cafe` are one
  tag, while marks that carry meaning in Hindi, Arabic or Thai stay). Authors use the same folding. The display name is
  NFC. `origin` (`USER` or `MODEL`) says who introduced the label.
- Limits are owned by `IdentificationRules.TAG_MAX` (name length) and `TAGS_MAX` (tags per book); every entry point
  reuses them (`TAG_INVALID`).
- `book_tag(book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)`: one row per book, tag and source.
  Rules (`BookTags`):
  - A tag is *shown* when at least one of its rows is not rejected.
  - Owner add: writes a `USER` row; if the model had assigned the tag, it then shows as `USER` and the model row stays.
  - Owner remove: deletes the `USER` row and sets `rejected_by_user` on a model row. The rejection is remembered, so
    `replaceModelTags` never brings the tag back. Owner restore clears the rejection.
  - Merging rows of the same source combines `rejected_by_user` with AND, the greatest confidence and the first
    non-null `llm_call_id`.
- `BookTagging.replaceModelTags(bookId, proposals)` is the entry point for another module to set the model tags: the
  proposals are in order of preference and the method decides under `OrganizationLock`, from the rows as they are then,
  which may be assigned (not removed by the owner, not tombstoned, within the room next to the owner's tags). Unknown
  names become tags with origin `MODEL`; a MODEL tag nothing refers to any more, the owner never touched
  (`tag.owner_touched`: kept, renamed, described, merged) and no collection uses is deleted (`prune`).
- `assignModelTags` / `assignModelCategories` only add (they never replace or prune); the CLASSIFY stage uses the
  `replace*` methods.
- Deleting a tag writes `tag_tombstone(normalized_name)`: the model does not create it again; creating the tag (by name
  on a book or in the vocabulary) lifts it. `TagVocabulary` hides MODEL tags that no book carries from lists and facets.
- `TagMatch` says when two labels are the same tag for matching (hyphen = space, trailing punctuation, parenthesised
  acronym; `C`, `C++`, `C#` stay distinct). The stored `normalized_name` is still `TextFolding.key` only: keeping the
  stored key means no re-folding migration, no merged tags and no broken collections; the richer form is computed when
  comparing and never stored.
- Upload tags reach the book through the synchronous catalog event `BookStored` (`BookTagging.on(BookStored)`), in the
  transaction that stores the book. The catalog does not know the tag tables.
- Renaming a tag to a name that exists (after normalisation) merges the two: the existing tag survives and the response
  carries its id, which differs from the path id. The normalisation migration merged tags that now collide (the oldest
  survives).

## Categories

- Two levels: a category (`parent_id` null) with optional subcategories. `CategoryTree` checks creating and moving
  (`CATEGORY_TOO_DEEP`, `CATEGORY_INVALID` for its own parent), sibling names are unique ignoring case
  (`CATEGORY_EXISTS`), names have at most 100 characters. A database trigger (`category_enforce_depth`) enforces the
  depth as a last line.
- Siblings are ordered by `ordinal`, then name. A new category, and one moved to another parent, goes to the end.
  `POST /api/categories/{id}/shift {direction: UP|DOWN}` swaps it with a neighbour. A negative ordinal is rejected.
- Deleting a category deletes its subcategories and assignments; books are never deleted. Moving changes the card
  facets of the books below it.
- `book_category(book_id, category_id, source, confidence, llm_call_id, rejected_by_user)`. The owner assigning a
  category takes it over (source `USER`); unassigning a model category keeps the row with `rejected_by_user`, and
  `CategoryService.replaceModelCategories` skips it. The owner assigning any category removes the book's MODEL
  categories in the same command (the owner's categorisation is authoritative); `replaceModelCategories` re-checks under
  the lock and assigns nothing while the book has a USER category. A rejected category is not in the card facets. A book in a
  subcategory is also found by its category, because the card stores the ancestors.
- Counts in the tree (`bookCount`) come from `book_card`; a category counts the books of its subcategories.

## API

| Call | Notes |
|---|---|
| `GET /api/tags[?q=&cursor=&limit=&id=]` | `{items, nextCursor}` by name, `origin` and `bookCount`; `limit` default 100, max 500; `id` (repeatable) returns those tags |
| `POST /api/tags`, `GET/PATCH/DELETE /api/tags/{id}` | `409 TAG_EXISTS`; delete removes the tag from every book; patch may merge |
| `GET /api/books/{id}/tags` | `{tags, rejected}`; tags carry `source` and `confidence` |
| `POST /api/books/{id}/tags {name}`, `DELETE /api/books/{id}/tags/{tagId}`, `POST .../{tagId}/restore` | one intent each, answered with `{tags, rejected}` |
| `GET/POST /api/categories`, `GET/PATCH/DELETE /api/categories/{id}`, `PUT .../{id}/parent`, `POST .../{id}/shift` | Tree with counts; `parentId` null moves to the top level |
| `GET /api/books/{id}/categories` | `{categories, rejected}` |
| `PUT/DELETE /api/books/{id}/categories/{categoryId}`, `POST .../{categoryId}/restore` | assign, unassign, restore |
| `POST /api/maintenance/card-facets[?bookId=]` | rebuilds card facets; `{rebuilt}` |

There is no call that replaces a whole list: a screen with an out-of-date list cannot undo what changed meanwhile.
Errors: `TAG_INVALID`, `TAG_NOT_FOUND`, `CATEGORY_NOT_FOUND`, `BOOK_NOT_FOUND`.

## Model classification

The CLASSIFY stage ([../processing/classify-stage.md](../processing/classify-stage.md)) writes model tags and categories
through `replaceModelTags` / `replaceModelCategories`; a re-run replaces the MODEL rows only. `TagVocabulary.nearest`
finds the existing tags a proposed label may mean (the trigram `%` operator, which uses the GIN index
`tag_name_trgm_idx`; the similarity threshold is set per statement; books are counted only for the rows returned).
Proposed shelves that do not exist become rows of `category_suggestion` (`CategorySuggestions`: `OPEN`, `ACCEPTED`,
`DISMISSED`); `GET /api/category-suggestions[?bookId=&status=]`, `POST .../{id}/accept` (creates the category and
subcategory, assigns the book as `USER`), `POST .../{id}/dismiss` (this book) and `POST .../{id}/never` (the path is
never suggested again for any book, table `category_suggestion_ban`).

### Suggested shelves (review by path)

A library classified before it had categories holds one open suggestion per book, many with the same
`normalized_path` (the folded `parent/name`). The owner reviews them per shelf instead of per book
(`CategorySuggestions.shelves`, `acceptShelf`, `dismissShelf`, `neverShelf`; `CategorySuggestionController`):

| Call | Notes |
|---|---|
| `GET /api/category-suggestions/shelves[?limit=&offset=]` | open suggestions grouped by path, largest first: `path` (send it back), display `parentName`/`name` of the earliest suggestion, `bookCount`, up to 5 `sampleTitles`, `existingCategoryId` when the path already is a category; totals cover every shelf; `limit` 1-500 (default 200), `offset` counts shelves |
| `GET /api/category-suggestions/shelves/books?path=&limit=&offset=` | the books of one shelf by title (`limit` max 1000; a client that wants more of them asks again with a larger `limit`, which cannot skip a book accepted meanwhile the way a moving `offset` can); `404 CATEGORY_SHELF_NOT_FOUND` |
| `POST /api/category-suggestions/shelves/accept {paths, parentName?, name?, categoryId?}` | up to 50 paths, one answer per path `{path, categoryId, books}` (`books` = suggestions this call closed). `name` (with optional `parentName`) accepts the shelf under another name, `categoryId` merges it into an existing category or subcategory; both need exactly one path, else `400 SHELF_REQUEST_INVALID`. With several paths a shelf that fails (a typed error, or an unexpected one, logged and reported as a generic text) is reported in its result (`error`), the others still run; a shelf that stopped after some books reports them in `books` and the reason in `error` |
| `POST .../shelves/dismiss {paths}`, `.../shelves/never {paths}` | dismiss the open suggestions of the paths; `never` also bans the paths |

Rules:

- Accept creates the category (and its parent) unless one with the same folded name exists (`ensureCategory`, under
  `OrganizationLock.lockTaxonomy`, so two accepts that both miss a category do not both create it), then assigns each
  book as `USER` through `CategoryService.assign` (which removes the book's MODEL categories and refreshes its card
  facets) and sets the suggestion `ACCEPTED` with the `category_id`. Books go in transactions of 200
  (`SHELF_CHUNK`): locks in id order, and a suggestion is closed with `WHERE status = 'OPEN'`, so a single accept or a
  classification run that got there first is not repeated.
- Idempotent: a path without open suggestions answers `books: 0` and creates nothing; an unknown path is
  `404 CATEGORY_SHELF_NOT_FOUND`. A classification run replaces only the OPEN suggestions of its book, and an accepted
  path stays `ACCEPTED`, so it is not proposed again; an owner category stays authoritative for later runs
  (`replaceModelCategories` assigns nothing).
- Locks, always in this order: taxonomy (`OrganizationLock.lockTaxonomy`: `CategoryService.create`/`update`/`move`, and
  every accept before it reads the taxonomy), then the books (id order), then the ban lock (`lockBans`: `never` and
  `replaceOpen`, which reads the ban under it). Reason: moving a category refreshes the facets of its books, which takes
  their locks, so nothing may take the taxonomy lock after a book's. Dismiss and never lock the books of the shelf's open
  suggestions in id order, so a classification run either finished before (its row is closed) or sees the path closed
  or banned. Nothing is locked after the ban lock: `never` closes the rows with a plain `UPDATE` (a book that got an
  open row after the books were selected is closed without its lock, which is safe because `replaceOpen` then sees the
  ban). `replaceOpen` takes the ban lock before it deletes or inserts a suggestion row, so no transaction waits for the
  ban lock while holding suggestion rows that `never` updates; it holds the ban lock to the end of its transaction,
  the last statements of a classification run.
- A shelf accepted into an existing category (merge) leaves the proposed names uncreated.

## Concurrency and facets

- Every write for a book takes `OrganizationLock` (`pg_advisory_xact_lock` on the book, taken in id order for bulk
  operations); `CardFacetProjector.refresh` and `ReadingStateService` take it too, so concurrent writes serialise
  instead of failing.
- `CardFacetProjector` rebuilds a book's facets from `book_tag`, `book_category` and reading state; `rebuild(bookId)` and
  `rebuildAll()` are idempotent.

## Rules

- Whoever changes tags, categories or reading state MUST call `CardFacetProjector.refresh` in the same transaction.
  Reason: the catalog search reads only `book_card`.
- Tags MUST be created through `TagDirectory` or `TagService`. Reason: concurrent creation of the same label must not
  race on the unique name.
- Code outside `organization` MUST attach model tags and categories through `replaceModelTags` and
  `replaceModelCategories`, never by writing the tables. Reason: they are the only places that honour a removal.
- Names MUST be normalised with `TextFolding`. Reason: tags and authors must agree on what "the same name" means.
