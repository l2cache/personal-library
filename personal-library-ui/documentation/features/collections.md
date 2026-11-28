# Collections and smart collections

Manual collections (a book in many) and smart collections (a saved search). Code in `src/features/collections`.

## Code locations

- `CollectionsSidebar.tsx` - the sidebar section rendered by `app/Shell.tsx`: a link per collection with its book
  count, "Smart" under smart ones, an orange `!` before the count when a smart collection needs attention or is unreadable, and
  a "New collection" (+) button that creates a manual collection.
- `AddToCollectionMenu.tsx` - the "Collections" button (`aria-label` `Add <title> to collections`) on every cover
  (`LibraryGrid`) and on the book page: a popover with a checkbox per manual collection and "New collection" +
  "Create and add".
- `SaveSmartCollection.tsx` - "Save as smart collection" next to the library search (shown only while some criterion is
  set).
- `CollectionPage.tsx` - `/collections/:collectionId`; `routes.tsx` registers it.
- `bookPageSection.tsx` - the book page section "Collections" (links to the collections that hold the book plus the
  menu), registered in `features/book/bookPageSections.ts`.
- `useCollections.ts` - queries and mutations (keys in `shared/queryKeys.ts`); `shared/collectionRefresh.ts` -
  `refreshSmartCollections`, the refresh rule below; `criteriaBody.ts` - conversion between the editor's `Criteria` and the API body.
- Tests: `AddToCollectionMenu.test.tsx`, `SaveSmartCollection.test.tsx`, `CollectionPage.test.tsx`; Playwright
  `e2e/collections.spec.ts`.

## Behaviour

- Ticking a checkbox in the menu puts the book into that collection, unticking takes it out; each is one call
  (`PUT`/`DELETE /api/collections/{id}/books/{bookId}`), so a stale menu cannot undo other changes. Smart collections
  are not listed in the menu: their books are decided by their criteria. A refusal (for example a duplicate name) is
  shown in `data-testid="collection-error"`.
- "Save as smart collection" asks for a name and stores the current criteria (the address-bar search), not the books;
  it then opens the collection. A refused name stays in the dialog.
- The collection page shows the name, kind badge, book count (`data-testid="collection-count"`), Rename and Delete (asks
  first; books are never deleted). A manual collection shows the books in the owner's order with "Move <title> earlier /
  later" and "Remove <title> from <collection>" under each cover. A smart one shows what the criteria match now, a
  summary of its criteria and "Edit criteria" (the filter editor plus search text, saved explicitly).
- A smart collection whose criteria refer to deleted tags, authors or categories (state `NEEDS_ATTENTION`) holds no
  books; the page shows `data-testid="collection-dangling"` and, for each deleted reference, "Remove this criterion"
  or a replacement picker (tag, author or category). "Apply repair" is enabled once every reference has a decision and
  sends one `PATCH` with `If-Match` carrying all of them, because the service refuses criteria that still name
  something that does not exist. When removing the deleted criteria would leave nothing to filter by, the panel
  (`data-testid="repair-empty"`) says a smart collection needs at least one and offers "Delete the collection" and
  "Edit criteria" instead of sending a request that would be refused.
- A smart collection whose stored criteria cannot be read (state `UNREADABLE`) shows the reason and the stored text
  (`data-testid="collection-raw-criteria"`); it can be renamed, deleted, or given new criteria ("Replace criteria").
- Changes carry the collection's version (`If-Match`); a stale page gets a refusal shown in the form, not an overwrite.
- Deleting a collection removes its cached queries before navigating, so its page does not briefly report "Collection
  not found".
- Refresh rule: a membership change refetches the lists (counts), that collection and the collections of that book;
  a change of the library content that a saved search can see (tags, categories, reading status, favourites, book
  corrections, uploads) calls `refreshSmartCollections`: when no cached list holds a smart collection nothing is
  refetched, otherwise the lists refetch and the smart collections' own pages are marked stale (they reload when
  shown). Counts stay correct without reloading pages nobody looks at.

## Rules

- A grid with page-specific controls MUST pass them as `LibraryGrid`'s `extra` render prop instead of copying the grid.
  Reason: favourites, statuses and the collections menu stay in one place.
- UI tests of popovers and modals MUST render `<MantineProvider env="test">`. Reason: transitions leave the content
  hidden in jsdom.
