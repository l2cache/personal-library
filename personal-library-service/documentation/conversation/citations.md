# Citations

A citation ties one claim of an answer to the place in a book that supports it. It is a snapshot made when the answer is
made.

## Code locations

- `conversation/Citation`, `CitationAnchor`, `CitationGap`, `CitationHighlight`; `conversation/internal/CitationMarkerParser`,
  `ParsedAnswer`, `Sentences`, `SpanNarrower`, `CitationBuilder`, `CitationHighlighter`, `AnchorRelocator`; `catalog/ExcerptPolicy`, `ExcerptPolicies`, `web/ExcerptPolicyController`;
  `processing/BookIndex.pageSpan`.
- Migrations: `V116_2__conversations.sql` (table `citation`), `V116_3__citation_marker_and_anchor.sql` (marker position and
  anchor).
- Tests: `CitationMarkerParserTest`, `CitationGapTest`, `ExcerptPolicyTest` (catalog), `SpanNarrowerTest`,
  `CitationSnapshotIT`, `AnchorRelocatorTest`, `CitationHighlightIT`, `CitationLinkAfterCacheWipeIT`.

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
  when the best one is very short, and a neighbouring sentence that carries at least two more words of the claim (the span
  never grows beyond 700 characters). A passage is book text whose lines are cut by the page layout, so `Sentences.splitBookText`
  ends a sentence at a full stop, a blank line, a heading-like line (up to four words, capital start, no punctuation, before
  a capital) or a list marker, and **not** at an ordinary line break: a sentence that runs over several lines or over a page
  break is taken whole; a passage that shares no word with the claim stays whole. `charStart`/`charEnd` are code
  points of the book text of `textGeneration`. When the span is narrower than the passage the pages are looked up from the
  span (`BookIndex.pageSpan` over `book_page_active`, only if the book still has that text generation); otherwise the
  passage's pages are used.
- **Excerpt.** `ExcerptPolicy` of the book (line breaks of the PDF inside the span become spaces; the anchor keeps the raw text): `FULL` (the span), `SHORT` (default; at most 400 characters, cut at a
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
- **Highlight.** `Citation.highlight` (`CitationHighlight`, column `citation.highlight`): `status`, the rectangles per page
  (`HighlightPage`: the PDF page and one rectangle per visual line; coordinates in [../processing/highlight.md](../processing/highlight.md)),
  the text generation and range they were found in, and `checkedGeneration`. Status `LOCATED`: the stored range, in the
  generation the citation was made from, which is still the book's text. `RELOCATED`: that generation is gone and the span
  was found again in the current text through the anchor. `NOT_LOCATED`: neither; no rectangles, the reader says so.
  See "Highlight rectangles" below.

## Highlight rectangles

`CitationHighlighter.compute` makes them; `HighlightService` (module `processing`) does the geometry.

- **When.** At answer completion (`AnswerService.complete`, before the citations are stored and sent, so the `citation` and
  `done` events carry them) and **lazily on the first read** of a citation that has none (`ConversationService.citation`, i.e.
  `GET /api/citations/{id}`), which is the backfill of the citations made before rectangles existed: no startup job, the
  cost (re-extracting the cited pages of one book) is paid once, when someone follows the link, and the result is stored.
  The conversation list endpoint does not compute them. A failure that may pass (PDF unreadable, book gone) leaves the
  citation without rectangles and never fails the answer or the read.
- **Own generation.** When the book's active text generation is the citation's, its `charStart..charEnd` is used.
- **Another generation.** When the book was extracted again, the span is looked for in the current text with the anchor
  (`AnchorRelocator`): the exact text (several hits: the one whose surroundings agree most with the stored context), then the
  letters and digits only (layout, hyphenation and punctuation differences), then the stored context (the text before and
  after, enclosing a span of about the original length). Nothing found is `NOT_LOCATED`: a guess would mark text that does
  not support the claim. A `NOT_LOCATED` citation is looked for again on a read when the book's generation is not the one
  recorded in `checkedGeneration`.
- **Rectangles outlive generations.** They are geometry of the PDF, so stored rectangles stay valid when the text is extracted
  again; the citation's own `textGeneration`, `charStart` and `charEnd` stay as the snapshot says.
- **Ad-hoc highlights** (the search page's passage links, no citation) use `GET /api/books/{id}/highlight`, which computes
  without storing and answers `TEXT_CHANGED` when the generation is gone, because only citations keep an anchor.

## The anchor

Next to the displayed fields a citation stores a `CitationAnchor` (column `citation.anchor`): the exact text of the
supporting span, up to 80 characters of the passage's text before it and after it, and the SHA-256 (hex, UTF-8) of the span
text. The anchor is stored whatever the book's excerpt policy shows, so the span can be found again in a later text
generation of the book (by the span text, or by the context when the text changed a little). It is never part of a response
(`@JsonIgnore`, hidden from the OpenAPI document); `ConversationStore.anchor` reads it.

## Durability

All citation data, rectangles included, is in PostgreSQL (`citation`, no foreign key to the book; the chunk is a pointer that is cleared when the
chunk is replaced, and a chunk that is gone when the citation is stored is stored as null instead of failing the answer).
`GET /api/citations/{id}` reads only that table: it works after the book was processed again or renamed, after the
container was recreated and with an empty cache. The reader route resolves from the book id and the page; the PDF itself is
streamed from the large object (Range requests do not use the cache). A citation without stored rectangles needs the PDF
once, which is materialised from PostgreSQL into the empty cache. `CitationLinkAfterCacheWipeIT` and the Playwright spec
`recreation/citation-link.spec.ts` (recreation with an empty cache) prove it.

**Rule.** Nothing a citation shows or needs to be followed MUST come from the cache or from a file. Reason: the link is
opened after the containers were recreated.

## How to change what a citation shows

Add the field to `Citation`, the column in a new migration, `ConversationStore` (insert and select) and `CitationBuilder`;
regenerate the UI types. Never fill a field from the cache or from a file: it must survive their loss.
