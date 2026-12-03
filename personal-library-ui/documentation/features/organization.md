# Organization: favourites, reading status, tags, categories

How the owner organises books. Code in `src/features/organization`; the grid and the book page embed its components.

## Code locations

- `ReadingControls.tsx` - `FavoriteToggle` (a star button, `aria-pressed`, label "Add/Remove <title> to/from favorites")
  and `ReadingStatusMenu` (a native select labelled `Reading status of <title>`; labels in `shared/readingStatus.ts`).
  Both save at once with `PUT /api/books/{id}/reading-state`.
- `TagEditor.tsx` - the tags of one book (`data-testid="tag-editor"`).
- `CategorySuggestions.tsx` - the shelves the model proposed when none of the owner's categories fits
  (`data-testid="category-suggestions"`); `ClassificationPanel.tsx` - Re-classify and "How the model decided"
  (`data-testid="classification-panel"`).
- `BookCategories.tsx` - the categories of one book (`data-testid="book-categories"`); `categoryOptions` builds the
  grouped select options and is reused by the search filters.
- `CategoryTree.tsx` - the taxonomy editor; `CategoryPages.tsx` - `/categories` (editor) and `/categories/:categoryId`
  (browse).
- `SuggestedShelves.tsx` - `/categories/suggestions`, the review of suggestions by shelf (`SuggestedShelvesPage`).
- `bookPageSection.tsx` - the section registered in `features/book/bookPageSections.ts`: favourite, reading status,
  tags and categories below the metadata form.
- `useOrganization.ts` - the query and mutation hooks (`['tags']`, `['categories']`, `['books', id, 'tags' |
  'categories' | 'reading-state']`, `['authors', ...]`); `routes.tsx` - routes and the "Categories" sidebar entry.
- Tests: `TagEditor.test.tsx`, `CategoryTree.test.tsx`, `ClassificationUi.test.tsx`,
  `SuggestedShelves.test.tsx`; Playwright `e2e/organize.spec.ts`, `e2e/classify.spec.ts`, `e2e/suggested-shelves.spec.ts`.

## Behaviour

- **Tags.** Each tag is a badge `<name> · <source>`: `you` for tags the owner attached, `model 83%` (with the model's
  confidence) for tags the model identified (`data-source` is `USER` or `MODEL`). Every badge has a remove button
  (`Remove tag <name>`); a removed model tag is remembered by the service and not assigned again. "Add tag" (suggests
  existing tags) plus "Add" attaches a tag; adding a tag the book already has does nothing. Each action is one call
  (`POST /api/books/{id}/tags`, `DELETE .../tags/{tagId}`, `POST .../tags/{tagId}/restore`), never a whole list, and the
  answer replaces the cached tags, so an out-of-date screen cannot undo a change made elsewhere. Removed model tags are
  listed under "Removed model tags" with a "Restore tag <name>" button. Tags are not edited in the metadata form.
- **Categories on a book.** Chips show `Category / Subcategory` and link to the browse page; "Add to category" is a
  searchable select grouped by category. Assign, unassign and restore (for removed model categories) are one call each.
- **Taxonomy editor.** Add a category, then "Add subcategory to <name>" under a category (not under a subcategory);
  Rename, Delete (asks first; a category with subcategories says so) and a "Move <name>" select (a subcategory can go to
  the top level or to another category; a category with subcategories cannot be moved) and up/down buttons ("Move <name>
  up/down") that reorder among the siblings. Counts come from the service
  (a category counts its subcategories' books). The service's refusal (`CATEGORY_EXISTS`, `CATEGORY_TOO_DEEP`) is shown
  in `data-testid="category-error"`.
- **`/categories/:categoryId`** shows the books of the category (including its subcategories) with the same grid as the
  library (`BookResults`); a category links its subcategories with their counts.
- Favourite and reading-status changes write the answer into the card in every cached grid page; no page is reloaded.
  Tag and category changes mark the cached grids stale (they reload when shown again).
- **Suggested categories** (`/categories/suggestions`, linked from `/categories` as "Review suggested categories (N
  shelves, M books)" while any is open). One card per shelf (`suggested-shelf`), the largest first: path, book count,
  a few titles and "Show all N books" (loads 200 books of the shelf, "Show more" 200 further ones by asking for a larger limit, up to the 1000 the service returns, then "first 1000 of N shown"). Buttons act on all its books at once through
  `POST /api/category-suggestions/shelves/...`: "Accept for all books", "Rename and accept" (category and subcategory
  fields, sent on the button, not per keystroke), "Accept into existing" (searchable select of the taxonomy, merges the
  shelf into it), "Dismiss" and "Never suggest". The checkboxes plus "Accept N selected" accept several shelves in one
  request, or in batches of 50 (`SHELF_BATCH`) when more are selected; a shelf that stopped early, or a batch that failed after earlier ones were accepted, is named in an alert with the count accepted, and the list reloads after a failed request too. A shelf whose path is already a category says "already a category". The per-book Accept and Dismiss stay on
  the book page. Hooks: `useSuggestedShelves`, `useSuggestedShelfTotals`, `useShelfBooks`, `useShelfActions` (they mark
  the tree, the grids and every book's cached data stale).

## Rules

- A component that changes favourite, status, tags or categories MUST use the hooks in `useOrganization.ts`. Reason:
  they keep the cached grids and vocabulary current.
- Model-assigned tags and categories arrive with `source: 'MODEL'` and are shown and removable like the owner's.

## Model classification (CLASSIFY stage)

- A model tag shows `keep` (adds the same tag as the owner's: `POST /api/books/{id}/tags`, so a re-run leaves it alone)
  and `why` (link to `/system/llm-calls/{llmCallId}`, the call that decided it). Owner tags show neither.
- **Suggested category** (`GET /api/category-suggestions?bookId=`): a chip `Parent / Name · model` with Accept (creates
  the category and assigns the book as the owner's) and Dismiss (not proposed again for the book), "Never suggest this category" (`POST .../never`: hidden for every book) and
  a `why` link. When the owner chose only a top-level category the chip is a subcategory of it.
  Nothing is created by the model.
- **Re-classify** (`POST /api/books/{id}/classification/rerun`) queues the stage again and reuses the stored answers
  (no cost). **Ask the model again** (`?force=true`, `reclassify-force`) forgets them and asks every model: the button
  says these are paid calls; it is disabled while a run is queued or running and during the cooldown (`nextForceAt`),
  and the server refuses it then too (409 / 429). "How the model decided" lists the proposals (`EXISTING`, `NEW`,
  `OWNER_HAS_IT`, `REJECTED`, `DELETED_BY_OWNER`, `CAPPED`), the category state and links to the calls; it shows the last
  completed run with its time and, while a new run is on its way, says so (`classification-completed`).
- When the CLASSIFY stage finishes (seen in the polled processing state) the hook `useProcessing` reloads the tags,
  categories, suggestions, classification report and vocabulary, so the page fills without a reload.
