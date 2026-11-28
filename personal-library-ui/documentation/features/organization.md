# Organization: favourites, reading status, tags, categories

How the owner organises books. Code in `src/features/organization`; the grid and the book page embed its components.

## Code locations

- `ReadingControls.tsx` - `FavoriteToggle` (a star button, `aria-pressed`, label "Add/Remove <title> to/from favorites")
  and `ReadingStatusMenu` (a native select labelled `Reading status of <title>`; labels in `shared/readingStatus.ts`).
  Both save at once with `PUT /api/books/{id}/reading-state`.
- `TagEditor.tsx` - the tags of one book (`data-testid="tag-editor"`).
- `BookCategories.tsx` - the categories of one book (`data-testid="book-categories"`); `categoryOptions` builds the
  grouped select options and is reused by the search filters.
- `CategoryTree.tsx` - the taxonomy editor; `CategoryPages.tsx` - `/categories` (editor) and `/categories/:categoryId`
  (browse).
- `bookPageSection.tsx` - the section registered in `features/book/bookPageSections.ts`: favourite, reading status,
  tags and categories below the metadata form.
- `useOrganization.ts` - the query and mutation hooks (`['tags']`, `['categories']`, `['books', id, 'tags' |
  'categories' | 'reading-state']`, `['authors', ...]`); `routes.tsx` - routes and the "Categories" sidebar entry.
- Tests: `TagEditor.test.tsx`, `CategoryTree.test.tsx`; Playwright `e2e/organize.spec.ts`.

## Behaviour

- **Tags.** Each tag is a badge `<name> · <source>`: `you` for tags the owner attached, `model 83%` (with the model's
  confidence) for tags the model identified (`data-source` is `USER` or `MODEL`). Every badge has a remove button
  (`Remove tag <name>`); a removed model tag is remembered by the service and not assigned again. "Add tag" (suggests
  existing tags) plus "Add" attaches a tag; adding a tag the book already has does nothing. The editor sends the whole
  list of names to `PUT /api/books/{id}/tags`. Tags are not edited in the metadata form.
- **Categories on a book.** Chips show `Category / Subcategory` and link to the browse page; "Add to category" is a
  searchable select grouped by category.
- **Taxonomy editor.** Add a category, then "Add subcategory to <name>" under a category (not under a subcategory);
  Rename, Delete (asks first; a category with subcategories says so) and a "Move <name>" select (a subcategory can go to
  the top level or to another category; a category with subcategories cannot be moved). Counts come from the service
  (a category counts its subcategories' books). The service's refusal (`CATEGORY_EXISTS`, `CATEGORY_TOO_DEEP`) is shown
  in `data-testid="category-error"`.
- **`/categories/:categoryId`** shows the books of the category (including its subcategories) with the same grid as the
  library (`BookResults`); a category links its subcategories with their counts.
- Every mutation refreshes the cached grids (`['books', 'list']`), so favourites, status and filters stay current.

## Rules

- A component that changes favourite, status, tags or categories MUST use the hooks in `useOrganization.ts`. Reason:
  they refresh the cached grids and vocabulary.
- Model-assigned tags and categories need no UI change: they arrive with `source: 'MODEL'` and are shown and removable
  like the owner's.
