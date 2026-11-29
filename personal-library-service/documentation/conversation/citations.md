# Citations

A citation ties one claim of an answer to the place in a book that supports it. It is a snapshot made when the answer is
made.

## Code locations

- `conversation/Citation`, `CitationGap`; `conversation/internal/CitationMarkerParser`, `ParsedAnswer`, `Sentences`,
  `SpanNarrower`, `CitationBuilder`; `catalog/ExcerptPolicy`, `ExcerptPolicies`, `web/ExcerptPolicyController`;
  `processing/BookIndex.pageSpan`.
- Tests: `CitationMarkerParserTest`, `CitationGapTest`, `ExcerptPolicyTest` (catalog), `SpanNarrowerTest`,
  `CitationSnapshotIT`.

## Output contract of an answer

The model writes Markdown with inline markers `[P3]` (also `[P1, P3]`, read as two markers) and, where grounding allows
it, `<gk>...</gk>` spans of general knowledge. `CitationMarkerParser.parse` reads it:

- A label that was not given to the model is dropped and listed in `report.unknownLabels`; a group keeps its known labels.
  A citation therefore always names a passage the model saw.
- `<gk>` tags are balanced (stray or doubled tags dropped, an open span closed); in strict grounding they are removed.
- Sentences are cut by `Sentences` (line breaks, full stops with abbreviation handling); a marker after the full stop
  belongs to the sentence it closes. A sentence is general knowledge when everything outside markers and tags is inside a
  `<gk>` span.
- Marker n of the cleaned text is citation n (`Citation.ordinal`); the cleaned text is what is stored as the message content.

## What a citation holds

`Citation`: `id`, `messageId`, `ordinal`, `label`, `chunkId` (null once the chunk was replaced), `bookId`, `sectionId`,
`title`, `authors`, `edition`, `chapterTitle`, `sectionTitle`, `headingPath`, `printedPage` / `printedPageEnd`,
`pdfPage` / `pdfPageEnd`, `textGeneration`, `charStart` / `charEnd`, `claim` (the sentence it supports), `excerpt`,
`gaps`, `highlight`, `createdAt`, `readerPath`.

- **Two page numbers.** `pdfPage` is the page of the PDF ("book page", never missing); `printedPage` is the label the book
  shows, which can differ (printed 23 is PDF page 41 in a book with front matter) and is null when the book shows none.
- **The supporting span.** `CitationBuilder` narrows the passage's own text (without the overlap its first chunk repeats)
  to the sentence that shares the most words (four letters or more, case and accents folded) with the claim, two sentences
  when the best one is very short; a passage that shares no word with the claim stays whole. `charStart`/`charEnd` are code
  points of the book text of `textGeneration`. When the span is narrower than the passage the pages are looked up from the
  span (`BookIndex.pageSpan` over `book_page_active`, only if the book still has that text generation); otherwise the
  passage's pages are used.
- **Excerpt.** `ExcerptPolicy` of the book: `FULL` (the span as it is), `SHORT` (default; at most 400 characters, cut at a
  word, ellipsis), `NONE` (no excerpt; the citation says `EXCERPT_NOT_PERMITTED`). Stored in `book.excerpt_policy`, read
  and set with `GET`/`PUT /api/books/{id}/excerpt-policy` (`{policy}`). The span's place is kept whatever the policy.
- **Gaps** are stated, never invented: `NO_PRINTED_PAGE` (of the cited page), `NO_EDITION`, `NO_AUTHOR`, `NO_CHAPTER`,
  `SECTION_KINDS_UNKNOWN` (from the passage, see [passage-retrieval.md](../retrieval/passage-retrieval.md)) and
  `EXCERPT_NOT_PERMITTED`. The UI shows each one in words.
- **`readerPath`** is always derived from the other fields (`Citation.readerPath`):
  `/books/{bookId}/read?page={pdfPage}&citation={id}&hl={charStart}-{charEnd}&gen={textGeneration}` (the `hl` and `gen`
  parts only when the span is known). It holds identifiers and numbers only.

## Durability

All citation data is in PostgreSQL (`citation`, no foreign key to the book, the chunk is a pointer cleared when the chunk is
replaced). `GET /api/citations/{id}` reads only that table: it works after the book was processed again or renamed, after
the container was recreated and with an empty cache. The reader route resolves from the book id and the page. The
`highlight` column (rectangles per page) exists and is null: no highlight geometry is computed yet.

## How to change what a citation shows

Add the field to `Citation`, the column in a new migration, `ConversationStore` (insert and select) and `CitationBuilder`;
regenerate the UI types. Never fill a field from the cache or from a file: it must survive their loss.
