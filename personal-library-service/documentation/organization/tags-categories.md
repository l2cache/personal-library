# Tags and categories

The owner's vocabulary for the library: flat tags (shared by owner and model) and a two-level subject taxonomy. Module
`organization`; conventions for aggregates are in [../architecture/aggregates.md](../architecture/aggregates.md).

## Code locations

- `organization/Tag` (table `tag`, aggregate root), `TagService` (vocabulary CRUD with usage counts), `TagDirectory`
  (package-private: find-or-create by normalised name, same ordered upsert as the catalog's `AuthorDirectory`).
- `organization/BookTag`, `TagSource`, `BookTags` (the rules for one book's tags, pure logic), `BookTagging` (loads and
  saves `book_tag`, the entry point for the owner and for model classification).
- `organization/Category` (table `category`, aggregate root), `CategoryTree` (the taxonomy rules over a snapshot),
  `CategoryService` (CRUD, move, delete, categories of a book, table `book_category`).
- `organization/CardFacetProjector` - writes the organization columns of `book_card` (see
  [../catalog/catalog-search.md](../catalog/catalog-search.md)).
- `organization/web/TagController`, `CategoryController`, `BookOrganizationController`.
- Migration `V100_1__organization_and_catalog_search.sql`.
- Tests: `BookTagsTest`, `CategoryDepthTest` (unit); `TagsAndCategoriesIT`.

## Tags

- A tag is a flat label identified by its lower-cased, whitespace-collapsed name (`normalized_name`, unique); `origin`
  (`USER` or `MODEL`) says who introduced the label. Names have at most 64 characters, a book at most 50 tags.
- `book_tag(book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)`: one row per book, tag and source, so
  an owner row and a model row of the same tag coexist. Rules (`BookTags`):
  - A tag is *shown* when at least one of its rows is not rejected.
  - The owner removing a tag deletes the owner row and sets `rejected_by_user` on the model row. The model row is kept
    on purpose: `BookTagging.assignModelTags` skips a tag whose model row is rejected, so a removed tag never comes
    back from the model. The owner can still add it again (an owner row).
  - Keeping a shown model tag in the list sent to `PUT /api/books/{id}/tags` leaves it a model tag.
- `BookTagging.assignModelTags(bookId, proposals)` is the entry point for model classification: unknown names become tags
  with origin `MODEL`, assignments carry confidence and the `llm_call` id.
- Tags supplied with an upload reach the book through the synchronous catalog event `BookStored`
  (`BookTagging.on(BookStored)`), in the transaction that stores the book. The catalog does not know the tag tables.

## Categories

- Two levels: a category (`parent_id` null) with optional subcategories. `CategoryTree` checks creating and moving
  (`CATEGORY_TOO_DEEP` when the parent is a subcategory or the moved category has subcategories; `CATEGORY_INVALID` for
  its own parent), sibling names are unique ignoring case (`CATEGORY_EXISTS`, also a unique index), names have at most
  100 characters. A database trigger (`category_enforce_depth`) enforces the depth as a last line.
- Siblings are ordered by `ordinal`, then name; a new category gets the next ordinal.
- Deleting a category deletes its subcategories and the assignments; books are never deleted. Moving changes the card
  facets of the books below it.
- `book_category(book_id, category_id, source, confidence, llm_call_id)`: one row per pair. A book assigned to a
  subcategory is also found by its category, because the card stores the ancestors too.
- Counts in the tree (`bookCount`) come from `book_card`; a category counts the books of its subcategories.

## API

| Call | Notes |
|---|---|
| `GET /api/tags[?q=&limit=]` | Vocabulary by name with `origin` and `bookCount`; `q` matches names containing or resembling it |
| `POST /api/tags`, `GET/PATCH/DELETE /api/tags/{id}` | `409 TAG_EXISTS`; delete removes the tag from every book |
| `GET/PUT /api/books/{id}/tags` | `PUT {names}` makes the names the shown tags (see the rules above); entries carry `source` (`USER` when the owner attached it) and `confidence` |
| `GET/POST /api/categories`, `GET/PATCH/DELETE /api/categories/{id}`, `PUT /api/categories/{id}/parent` | Tree with counts; `parentId` null moves to the top level |
| `GET/PUT /api/books/{id}/categories` | `PUT {categoryIds}` replaces; a category already assigned keeps its source |

Errors: `TAG_INVALID`, `TAG_NOT_FOUND`, `CATEGORY_NOT_FOUND`, `BOOK_NOT_FOUND`.

## Rules

- Whoever changes tags, categories or reading state MUST call `CardFacetProjector.refresh` in the same transaction.
  Reason: the catalog search reads only `book_card`.
- Tags MUST be created through `TagDirectory` or `TagService`. Reason: concurrent creation of the same label must not
  race on the unique name.
- Code outside `organization` MUST add model tags through `BookTagging.assignModelTags`, never by writing `book_tag`.
  Reason: it is the only place that honours a removed tag.
