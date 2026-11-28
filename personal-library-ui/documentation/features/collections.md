# Collections and smart collections

Manual collections (a book in many) and smart collections (a saved search). Code in `src/features/collections`.

## Code locations

- `CollectionsSidebar.tsx` - the sidebar section rendered by `app/Shell.tsx`: a link per collection with its book
  count, "Smart" under smart ones, an orange `!` before the count when a smart collection refers to deleted items, and
  a "New collection" (+) button that creates a manual collection.
- `AddToCollectionMenu.tsx` - the "Collections" button (`aria-label` `Add <title> to collections`) on every cover
  (`LibraryGrid`) and on the book page: a popover with a checkbox per manual collection and "New collection" +
  "Create and add".
- `SaveSmartCollection.tsx` - "Save as smart collection" next to the library search (shown only while some criterion is
  set).
- `CollectionPage.tsx` - `/collections/:collectionId`; `routes.tsx` registers it.
- `bookPageSection.tsx` - the book page section "Collections" (links to the collections that hold the book plus the
  menu), registered in `features/book/bookPageSections.ts`.
- `useCollections.ts` - queries and mutations (keys `['collections', 'list' | 'one' | 'books', ...]` and
  `['books', id, 'collections']`); `criteriaBody.ts` - conversion between the editor's `Criteria` and the API body.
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
- A smart collection whose criteria refer to deleted tags, authors or categories shows
  `data-testid="collection-dangling"` with the count and "Remove from criteria"; the service refuses the clean-up when
  nothing else would remain, and the message appears in the same notice. The sidebar marks such a collection.
- Changes of tags or categories, uploads and every collection change invalidate `['collections']`, so counts in the
  sidebar and the books of a smart collection follow.

## Rules

- A grid with page-specific controls MUST pass them as `LibraryGrid`'s `extra` render prop instead of copying the grid.
  Reason: favourites, statuses and the collections menu stay in one place.
- UI tests of popovers and modals MUST render `<MantineProvider env="test">`. Reason: transitions leave the content
  hidden in jsdom.
