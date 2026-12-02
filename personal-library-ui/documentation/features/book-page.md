# Book page

`/books/:bookId`: one book with its cover, editable identification, readiness, actions, favourite, reading status, tags and categories. Code in
`src/features/book`.

## Code locations

- `BookPage.tsx` - layout, loading and "Book not found" states; `routes.tsx` - the route (a `Feature`, registered in
  `app/routes.tsx`).
- `MetadataForm.tsx` - the editable fields and the Save button; `patchOf` builds the PATCH body from what changed.
- `useBookDetail.ts` - `useBookDetail` (query `['books', bookId]`, shared with the reader), `useUpdateBook`
  (`PATCH /api/books/{id}` with `If-Match` = the version of the loaded book; the answer replaces the cached book and
  refreshes the grid) and `useRetryIdentification` (`POST /api/books/{id}/identification`).
- `provenance.ts` - the text under each field: "Entered by you", "Identified by the model", "From the PDF properties",
  "From the file name".
- `bookPageSections.ts` - the registry of sections other features contribute; `features/reader/bookPageSection.tsx`
  contributes the "Read" button, `features/organization/bookPageSection.tsx` the favourite, reading status, tags and
  categories ([organization.md](organization.md)), `features/processing/bookPageSection.tsx` the Processing panel (see
  [book-processing.md](book-processing.md)), `features/collections/bookPageSection.tsx` the collections
  ([collections.md](collections.md)) and `features/contents/bookPageSection.tsx` the Contents list: every section with
  its printed and PDF page, linking to `/books/:id/read?page=N` (`ContentsPanel.tsx`, `data-testid="contents-panel"`;
  hidden until sections exist), `features/summaries/bookPageSection.tsx` the Summaries section (see [summaries.md](summaries.md)), `features/knowledge/bookPageSection.tsx` the References section
  (`ReferencesTab.tsx`, `useReferences.ts`) and `features/discovery/bookPageSection.tsx` the Related books and Overlap sections
  (`RelatedBooks.tsx`, `BookOverlapSection.tsx`) and `features/graph/bookPageSection.tsx` the Knowledge graph section.
- Tests: `BookPage.test.tsx`, `features/knowledge/ReferencesTab.test.tsx`, `features/discovery/RelatedBooks.test.tsx`;
  Playwright `e2e/catalog.spec.ts`, `e2e/references.spec.ts`, `e2e/discovery-compare.spec.ts`.

## Behaviour

- The header shows the cover, the readiness badge, title, authors and the actions: the sections registered with area
  `actions` (Read) and the Download button (the original PDF as an attachment). Below: file facts, the indexing plan
  (mode and the table-of-contents pages given at upload) and the form.
- The form edits title, subtitle, authors, edition, publisher, year, ISBN, language, description (tags are edited in the organization section below the form).
  Save is enabled only when something changed and the title is not empty; it sends only the changed fields. An emptied
  optional field is sent as an empty string and the service clears it. After saving, the fields show "Entered by you".
  Authors are added with Enter only (a comma is part of the name). A correction made on a stale page is refused by the service (`412`) and the form shows its message.
- A book with `identificationState` `FALLBACK` shows an orange alert (`data-testid="identification-alert"`) with the
  failure reason (for an empty model answer: "The model returned no title") and a link to the failed model call.
- The button "Identify again" (`data-testid="identify-again"`) is shown in every state. It calls
  `POST /api/books/{id}/identification`, replaces the cached book with the answer's `book` (values with provenance
  "Entered by you" are kept; a worse model answer never erases an earlier good one) and shows the outcome in
  `identification-outcome`: "Identified again.", "The earlier identification was kept: <reason>" (outcome `KEPT`) or
  "Not identified: <reason>" (outcome `FALLBACK`). A 409 `BOOK_IDENTIFICATION_IN_PROGRESS` is shown as the error.
- The readiness badge adds "Ready for discovery" (`data-testid="discovery-badge"`) when the book is ready for questions and
  `discoveryReadyAt` is set; the detail line below it gives the instant. When `discoveryGaps` (parts that could not be read) or
  `discoverySkipped` (parts left unread over the extraction's limit) is above zero the badge reads "Ready for discovery ·
  partly read" and the detail line says which: "partly read: 10 of 50 parts not read" and/or "N parts
  could not be read". A book that is ready for
  questions and not yet ready for discovery shows "Discovery pending" (`discovery-pending`). The grid cards show the badge
  (without the gap count).
- The processing panel's polling refreshes the References section when `LINK_KNOWLEDGE` finishes and the book and the grid
  when `OVERLAP` finishes (`useProcessing.ts`).
- The References section (`data-testid="references-section"`) has two tabs. "Works referenced" lists each work the author
  names once (`reference`): title, authors, year, "In your library" with a link to the book (`reference-book`) or "Not in your
  library" ("Not sure it is in your library" while the resolution is undecided), and every place where the author names it
  (`reference-mention`), each a link to the reader at those words (`PDF p. N`, with "(passage)" when only the page is known).
  "Cited by" lists the books of the library that name this one, each with its own places. Both tabs say so when empty and
  show an error alert when their request fails. Data: `GET /api/books/{id}/references` and `/cited-by`
  ([../../../personal-library-service/documentation/knowledge/references.md](../../../personal-library-service/documentation/knowledge/references.md)).
- The Related books section (`related-books-section`) lists the books related to this one (`related-book`: title link,
  authors, a badge on a book that is not ready for discovery) with a line per reason (`related-reason`, `data-kind`: overlap,
  shared concepts, a reference either way, the same author, the same category). Before this book is ready for discovery the
  service says that only author and category relate books (a note), and an empty list carries the note that says why.
  Data: `GET /api/books/{id}/related`
  ([../../../personal-library-service/documentation/discovery/overlap-and-related.md](../../../personal-library-service/documentation/discovery/overlap-and-related.md)).
- The Overlap section (`book-overlap-section`) lists the books that share content with this one (`book-overlap`): the share of
  each book, the first three pairs of sections with their topic as reader links, and "Compare in detail"
  (`book-overlap-compare`), which opens `/discovery?tab=overlap&a=<this>&b=<other>`. A book that is not ready for discovery says
  that the overlap is worked out when it is ready (`overlap-not-ready`) instead of claiming that nothing overlaps; a ready book
  with none says so (`overlap-none`). Data: `GET /api/books/{id}/overlaps`
  ([../../../personal-library-service/documentation/knowledge/overlap.md](../../../personal-library-service/documentation/knowledge/overlap.md)).
- The Knowledge graph section (`book-graph-section`) is closed until the reader opens it (`graph-section-toggle`); then two tabs show
  the book's reading order and concept map, with "Open larger" and "Show on the library map". See [graph.md](graph.md).

## Rules

- A feature that adds something to the book page MUST export a `BookPageSection` from
  `features/<name>/bookPageSection.tsx` and add one line to the array in `bookPageSections.ts`; it MUST NOT edit
  `BookPage.tsx`. Reason: parallel features would otherwise conflict in one file.
- The form is keyed by book id and keeps its own draft; after a successful save the draft is reset from the answer.
