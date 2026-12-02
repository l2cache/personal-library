# Summaries

Reading the summaries the SUMMARIZE stage stored for a book: on the book page and in the reader. Nothing here asks a model.
Data: `GET /api/books/{id}/summaries` and `.../summaries/sections/{sectionId}`
([../../../personal-library-service/documentation/knowledge/summaries.md](../../../personal-library-service/documentation/knowledge/summaries.md)).

## Code locations

`src/features/summaries`:

- `useSummaries.ts` - `useSummaries` (the overview; polled every 3 s while the stage is `QUEUED` or `RUNNING`, every 30 s while
  it waits for a batch), `useSummaryBranch` (the texts of one section and what is below it), `stateMessage` (the sentence for a
  stage state), `nodeAtPage` and `summarisedFrom` (the section that holds a page, using the pages each section spans, and the nearest section above it with a summary). When the overview changes, the branches read so far are invalidated, so an opened group follows the stage.
- `SummariesPanel.tsx` - the section of the book page (`bookPageSection.tsx`, `data-testid="summaries-section"`); `groupNodes`.
- `SummaryBlock.tsx` - one summary: text, the sample note, how it was made, the passages it rests on.
- `ReaderSummaryPanel.tsx` - the reader's panel.
- Tests next to them (`fixtures.ts` holds the overview they share); Playwright `e2e/summaries.spec.ts` (its book uses
  `tocAtBackBook(undefined, true)`: chapters long enough to be summarised).

## Behaviour

- Book page: the section is absent when the stage is done and wrote nothing. Otherwise a state note (`summaries-state`) says
  "Summaries are being written", the queued note, "have not been written for this book", the skip reason or the
  failure; the summary of the whole book (`book-summary`) follows, then the sections.
- Sections are grouped for reading: a part is a heading, each chapter (or other top section) is an accordion item. Opening an
  item reads its branch once and shows the chapter's summary (badge "Chapter summary") and every section below it:
  title, pages, "Read this section" (the reader at its first page), the summary, and the passages it rests on, each a link that
  opens the reader at the passage. Sections without a summary of their own say why (folded into the chapter, could not be
  summarised with the reason, a part).
- A section with a summary that its group's answer did not hold (the group is longer than 200 sections) says so and offers "Load this summary".
- A summary of a sample says "Summary of a sample of N of M passages".
- Reader: the panel resolves the page to the last listed section that starts on or before it, then to the nearest section
  above that has a summary; it says when the summary is the chapter's. Without a summary it says why (stage state, or the gap
  reason, or "no summary"; a page after every section that reaches it, such as the index, has none) and shows the book's summary when there is one.

## Rules

- The overview has no section text and the branch is read when an item opens: a book with hundreds of sections is never read
  in one request.
- Reader links of passages come from the service (`readerPath` of a support); a section's own link is built from its page
  like the Contents list does.
