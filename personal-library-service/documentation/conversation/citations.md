# Citations

A citation ties one claim of an answer to the place in a book that supports it. It is a snapshot made when the answer is
made.

## Code locations

- `conversation/Citation`, `CitationAnchor`, `CitationGap`; `conversation/internal/CitationMarkerParser`, `ParsedAnswer`,
  `Sentences`, `SpanNarrower`, `CitationBuilder`; `catalog/ExcerptPolicy`, `ExcerptPolicies`, `web/ExcerptPolicyController`;
  `processing/BookIndex.pageSpan`.
- Migrations: `V116_2__conversations.sql` (table `citation`), `V116_3__citation_marker_and_anchor.sql` (marker position and
  anchor).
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
  `<gk>` span. The parser makes one pass over the text, so a long answer is read in time proportional to its length.
- Marker n of the cleaned text is citation n (`Citation.ordinal`); the cleaned text is what is stored as the message content.

## What a citation holds

`Citation` holds the identity (id, message, ordinal, label), where its marker stands in the answer, what the passage came
from (the chunk, book, section, title, authors, edition, chapter, section title and heading path), where the supporting
span is (printed page and PDF page with their ends, the text generation and the character range), the claim, the excerpt,
the gaps, the highlight rectangles, and the reader route.

- **Marker position.** `markerStart` is the index of the citation's `[Pn]` marker in the stored answer text, counted in
  UTF-16 units as a browser counts. The service is the only owner of marker positions: a reader draws a chip at that index
  when the text there is that marker, and shows the marker as plain text otherwise. It never pairs a marker with a
  citation by counting markers itself. The position is of the cleaned text, after unknown labels were dropped and groups
  were split.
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
  and set with `GET`/`PUT /api/books/{id}/excerpt-policy` (`{policy}`). The span's place is kept whatever the policy. The
  policy is applied when the answer is made and the result is stored with the citation: changing a book's policy later
  does not change citations that exist. `message_passage` keeps the whole text of every passage the model was given,
  whatever the policy; the API returns those passages without their text.
- **Gaps** are stated, never invented: `NO_PRINTED_PAGE` (of the cited page), `NO_EDITION`, `NO_AUTHOR`, `NO_CHAPTER`,
  `SECTION_KINDS_UNKNOWN` (from the passage, see [passage-retrieval.md](../retrieval/passage-retrieval.md)) and
  `EXCERPT_NOT_PERMITTED`. The UI shows each one in words.
- **`readerPath`** is always derived from the other fields (`Citation.readerPath`):
  `/books/{bookId}/read?page={pdfPage}&citation={id}&hl={charStart}-{charEnd}&gen={textGeneration}` (the `hl` and `gen`
  parts only when the span is known). It holds identifiers and numbers only.
- **Highlight.** `Citation.highlight` is null: no rectangles are stored with a citation. The reader link carries the span.

## The anchor

Next to the displayed fields a citation stores a `CitationAnchor` (column `citation.anchor`): the exact text of the
supporting span, up to 80 characters of the passage's text before it and after it, and the SHA-256 (hex, UTF-8) of the span
text. The anchor is stored whatever the book's excerpt policy shows, so the span can be found again in a later text
generation of the book (by the span text, or by the context when the text changed a little). It is never part of a response
(`@JsonIgnore`, hidden from the OpenAPI document); `ConversationStore.anchor` reads it.

## Durability

All citation data is in PostgreSQL (`citation`, no foreign key to the book; the chunk is a pointer that is cleared when the
chunk is replaced, and a chunk that is gone when the citation is stored is stored as null instead of failing the answer).
`GET /api/citations/{id}` reads only that table: it works after the book was processed again or renamed, after the
container was recreated and with an empty cache. The reader route resolves from the book id and the page.

## How to change what a citation shows

Add the field to `Citation`, the column in a new migration, `ConversationStore` (insert and select) and `CitationBuilder`;
regenerate the UI types. Never fill a field from the cache or from a file: it must survive their loss.
