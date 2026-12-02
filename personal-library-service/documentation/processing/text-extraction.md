# Text extraction

The `EXTRACT_TEXT` stage: the full text of every page in PostgreSQL, in reading order, with global character offsets, plus
the `COVER` backfill stage. Module `processing`. Job mechanics are in [pipeline-and-jobs.md](pipeline-and-jobs.md).

## Code locations

- `processing/internal/ExtractTextStage` - the stage, generations, the text-layer rule; `PdfTextExtractor` - PDFBox page
  by page, de-hyphenation, margin tokens, normalisation, `EXTRACTOR_VERSION`; `PageLayout` - columns and reading order.
- Tables `book_page` (one row per page and generation), `book_text` (one row per book, names the active generation) and
  the view `book_page_active` (the pages of the active generation), migration `V060_1__processing.sql`.
- `PdfTextExtractor.geometry` extracts chosen pages again with the position of every glyph, for highlights: see [highlight.md](highlight.md).
- `processing/internal/CoverStage` -> `catalog/CoverService` - cover backfill.
- Tests: `TextExtractionDeterminismTest`, `ReadingOrderTest`, `PipelineRunsLocalStagesIT`, `NoTextLayerIT`,
  `StageFencingIT`, `CoverBackfillIT`.

## Model

- **Offsets.** The book's text is its pages joined by one newline. Offsets count **Unicode code points**, the unit of
  PostgreSQL's `substr` and `char_length` (not UTF-16 code units, the unit of Java's `String.length`). `char_start` of
  page n is the sum of the code point lengths of the earlier pages plus one per earlier page; `char_end` is exclusive
  (`char_end - char_start` is `char_length(text)`). A passage is `(book, charStart, charEnd)`; SQL slices it with
  `substr(text, charStart + 1, charEnd - charStart)` and Java with `String.offsetByCodePoints(0, offset)`, and both give
  the same characters also for characters outside the BMP. Pages map to a passage by range lookup. The stored text of a page is
  in reading order (see below), not in the order the PDF draws it, and it is normalised and de-hyphenated; a position
  in it is a position in that text, not in the PDF content stream.
- **Reading order.** `PageLayout` cuts a page recursively: a vertical cut where a strip at least 8 pt wide (or one glyph
  high, whichever is larger) is free of glyphs over the whole height of the region (column gutter, gap before a
  sidebar); when there is none, a horizontal cut at a free band clearly larger than the usual space between two lines
  (a full-width heading above columns). A strip beside fewer than 3 % of the glyphs, or a group narrower than 40 pt,
  is not a column. Regions are read left to right and top to bottom; the header margin (top 8 %) first, the footer
  margin (bottom 8 %) last. A region that cannot be cut but whose lines break at wide gaps (a table) keeps the order in
  which the PDF drew it, because a geometric sort would interleave the cells; every other region is sorted by line,
  then by position. When the layout cannot decide, the drawing order stands. Every region ends its last line
  (`setArticleEnd` is a line break): without it the last line of one region ran on into the first line of the next, and
  a heading that is a region of its own (a larger font above a gap) was glued to the body line below it, which the
  section mapper cannot find as a heading. `PdfTextExtractor.OUTPUT_VERSION` was raised with that fix.
- **De-hyphenation.** A line that ends in a hyphen (U+002D, U+2010) after a letter, followed by a line that starts in a
  lower-case letter, loses the hyphen and the line break (`inter-` + `national` is `international`); a following
  capital, digit or symbol keeps both. Soft hyphens (U+00AD) are removed. The rule works on the lines of one page, so a
  word broken across a page stays broken.
- **Determinism.** `PdfTextExtractor` fixes every PDFBox setting and `normalise` (line endings `\n`, control characters
  and NUL dropped, unpaired surrogates replaced, trailing whitespace of the page removed). The same file gives the same
  text and offsets. `book_text.extractor_version` records `pdfbox-<version>/<n>`; it changes when PDFBox, the settings,
  the layout, the de-hyphenation or the normalisation change, which signals that stored text may differ from a fresh
  extraction.
- **Strings from a PDF.** `shared/PdfText.sanitise` is the one gate for every string that comes out of a PDF; `normalise`
  is it plus the trailing-whitespace rule. It drops NUL and every other control character except tab and newline, so
  a UTF-16 string read as single bytes (`T\0i\0t\0l\0e`, either byte order) arrives as `Title`; it makes line
  endings `\n` and replaces unpaired surrogates. It is applied where the strings enter the domain: page text
  (`PdfTextExtractor`), the document properties and the first/last pages text of identification (`PdfExtractor`),
  outline titles, heading lines and outline anchors (`PdfStructure`) and page labels (`PageLabelService.read`). PostgreSQL
  text cannot hold U+0000; a NUL in an outline title once failed `SECTION_MAP` of a book on every attempt.
  The upload file name (`UploadService.displayName`) passes it too. Model answers are cleaned of U+0000 by `model/internal/ModelOutput` in `DefaultGenerationGateway` and in the batch settlement (`BatchService`): the character and, for an answer with an output schema, every JSON escape of it (backslash, u, four zeros) are removed, as is U+0000 from every streamed delta and from the arguments of a tool call before its handler runs, so titles, summaries and jsonb payloads built from the parsed answer never carry NUL; the call log keeps the vendor text unchanged. Decision answers carry no free text. Tests: `PdfTextTest`, `PdfStringsTest`, `OutlineFallbackIT`, `ModelOutputTest`, `ModelOutputNulIT`, `UploadDisplayNameTest`.
- **Generations.** Every run writes its pages under a new `generation` number (`book_text_generation_seq`) in
  transactions of 25 pages (`StageContext.fenced`, each verifying the lease). Nothing reads a generation until the final
  transaction (`StageContext.complete`) sets `book_text.generation` to it, deletes the other generations of the book and
  marks the job `DONE`. Readers use `book_page_active`, so they see the old text or the complete new text, never part of
  it, and no transaction lasts longer than one batch. Pages of generations that are not active (a cancelled or failed
  run) are deleted at the start of the next run. A run that lost its lease cannot write: its next batch is rejected, and
  its pages are removed by the run that took over.
- **Failure.** Only a page PDFBox cannot parse (a content stream error) is a page-level failure: empty text, counted in
  `book_text.failed_pages`, one summary log line per book. A failure of the file or the thread (closed channel, missing
  file, disk error, interruption, an `Error`) fails the stage; it is retried. When more than 2 pages and more than 10 %
  of the pages failed, the stage fails instead of storing a hollow book.
- **No text layer.** A page "has text" with at least 25 non-whitespace characters. The book has a text layer when text is
  on at least 1 body page in 20. The body is every page except the first and last 12 when the book has more than 48
  pages, otherwise all pages, so a scan with a few typeset front-matter pages is still flagged. The rule is a character
  count, never a model decision. The result is `book_text.has_text_layer`; when false the book ends `NO_TEXT_LAYER`,
  stages that read the text are `SKIPPED`, the others still run, and the book page explains that it cannot be searched.
- **Margin tokens.** While extracting, every page-number candidate of the lines in the top and bottom 8 % of the page is
  stored in `book_page.header_tokens` / `footer_tokens` (arrays, nearest the page edge first): the first and the last
  word of a line when it is an arabic number or a roman numeral. A footnote line contributes its candidates too; the
  fitter in [printed-pages.md](printed-pages.md) chooses the consistent sequence.
- **Log noise.** PDFBox's per-page "Using fallback font" warnings are off (`logging.level.org.apache.pdfbox.pdmodel.font`
  is `ERROR`), and so are FontBox's reports of malformed tables in an embedded TrueType font, such as
  "GlyphSubstitutionTable ... implausible" (`logging.level.org.apache.fontbox.ttf` is `OFF`): FontBox skips such a table and
  goes on, and neither the text nor the glyph positions of highlights depend on it. A page that cannot be read is still
  counted and reported by the extractor.

## Memory

The stage holds one batch of 25 pages and PDFBox's page; the PDF is read from a local copy with a temp-file-only stream
cache. The container bounds the JVM: the image starts it with `-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError` and
the compose service has `mem_limit: ${PL_SERVICE_MEMORY:-1g}`.

## Cover backfill

Books catalogued before covers existed (or whose page 1 failed to render at upload) have no `book_image` rows. The
`COVER` stage has no predecessor and calls `CoverService.ensureCover`: nothing when a cover exists, otherwise page 1 is
rendered like at upload and stored with the thumbnail, and the grid card is refreshed. A page that cannot be rendered
still ends the stage `DONE` ("the book has no cover"). Because existing books get jobs at startup, the backfill reaches
them after an upgrade.

## Rules

- The extraction MUST NOT call a model.
- A change to the PDFBox settings, the layout, the de-hyphenation or `normalise` MUST raise
  `PdfTextExtractor.OUTPUT_VERSION`. Reason: it is part of `EXTRACTOR_VERSION` (stored text and offsets are attributable
  to the algorithm that produced them) and it is the stage version of `EXTRACT_TEXT`, which makes books extracted
  earlier get the new text, and the stages behind it run again, on the next start.
- A string read from a PDF MUST pass `PdfText.sanitise` where it enters the domain: outline titles, heading lines, page labels,
  document properties and the page text sent to identification. Reason: NUL cannot be stored in PostgreSQL text and fails the whole stage.
  Strings that come from a model are not covered by it: `model/internal/ModelOutput` does that at the generation gateway.
- Offsets MUST be counted in code points. Reason: SQL and Java must slice the same characters.
- Readers of page text MUST read `book_page_active`, never `book_page` directly. Reason: other generations are staging
  or garbage.
- Pages MUST be written in order, one batch at a time, through `StageContext.fenced`. Reason: bounded memory and
  transaction length, and no write from a stale execution.
- An I/O failure MUST NOT be turned into an empty page.
