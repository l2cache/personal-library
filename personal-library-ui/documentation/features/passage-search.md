# Search inside books

Page `/search` (sidebar "Search inside books"; the book page has a "Search inside" button that opens
`/search?book=<id>`; `?collection=` and repeated `?books=` also prefill the scope). Code: `src/features/search/`.

## Code locations

- `SearchPage.tsx` - query, `ScopePicker`, search settings (passages, mode, judge relevance, diversify, bibliography),
  results.
- `ScopePicker.tsx` - **reusable** component: `value: ScopeDocument` and `onChange` (controlled), or `initialScope` with an
  optional `onChange` (the picker keeps the scope itself), `showSummary`. Kinds: entire
  library, collection, selected books (`BookSelect.tsx`), one book, chapter or section (`SectionPicker.tsx`: the contents
  of the book as a tree built with `buildTree`; contents, index and sections not placed in the text are disabled). The
  conversation composer uses it ([conversations.md](conversations.md)).
- `ScopeSummary.tsx` - asks `POST /api/scopes/resolve` (never cached: a collection is evaluated each time) and shows
  "This question will consult: ..." with the books, the section and its pages, and the books left out with the reason; an
  unusable scope shows the problem instead.
- `PassageResults.tsx` - passage cards: book, authors, edition, heading trail, "p. 23 · PDF 41", gap badges for what
  the citation lacks, scores, relevance, dropped passages, a "Reranker unavailable" alert (with the reason) when the reranker
  was asked for and could not run, notes, link "Open in reader".
- `scope.ts`, `useSearch.ts`, `fixtures.ts` (test data).

## Open link

`/books/:id/read?page=<first PDF page>&hl=<coreStart>-<charEnd>&gen=<text generation>`. The reader opens the page; the
range and generation travel in the URL as the description of that passage on that page. The reader does not use them
(see [reader.md](reader.md)).

## Tests

`ScopePicker.test.tsx`, `PassageResults.test.tsx`, `SearchPage.test.tsx`; e2e `e2e/passage-search.spec.ts`.
