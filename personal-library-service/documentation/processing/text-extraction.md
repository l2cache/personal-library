# Text extraction

The `EXTRACT_TEXT` stage: the full text of every page in PostgreSQL, with global character offsets, plus the `COVER`
backfill stage. Module `processing`. Job mechanics are in [pipeline-and-jobs.md](pipeline-and-jobs.md).

## Code locations

- `processing/internal/ExtractTextStage` - the stage, the text-layer rule; `PdfTextExtractor` - PDFBox page by page,
  margin tokens, normalisation, `EXTRACTOR_VERSION`.
- Tables `book_page` (one row per page) and `book_text` (one row per book), migration `V060_1__processing.sql`.
- `processing/internal/CoverStage` -> `catalog/CoverService` - cover backfill.
- Tests: `TextExtractionDeterminismTest`, `PipelineRunsLocalStagesIT`, `NoTextLayerIT`, `CoverBackfillIT`.

## Model

- **Offsets.** The book's text is its pages joined by one newline. `book_page.char_start` of page n is the sum of the
  lengths of the earlier pages plus one per earlier page; `char_end` is exclusive (`char_end - char_start` is the length
  of `text`). A passage is therefore `(book, charStart, charEnd)` and maps to pages by range lookup.
- **Determinism.** `PdfTextExtractor` fixes every PDFBox setting (sort by position, separators, no formatting) and
  `normalise` (line endings `\n`, control characters and NUL dropped, unpaired surrogates replaced, trailing whitespace
  of the page removed). The same file gives the same text and offsets. `book_text.extractor_version` records
  `pdfbox-<version>/<n>`; it changes when PDFBox or the settings or the normalisation change, which signals that stored
  text may differ from a fresh extraction.
- **Streaming.** The PDF is opened from a local copy with a temp-file-only stream cache, one page is extracted at a time
  and written in batches of 25 pages inside one transaction that first deletes the book's earlier pages. An interrupted
  run therefore leaves nothing, and a repeated run is identical. A page PDFBox cannot read is stored as empty text and
  counted in `book_text.failed_pages`; it does not fail the book.
- **No text layer.** A page "has text" with at least 25 non-whitespace characters; the book has a text layer when text is
  on at least 1 page in 20 (`ExtractTextStage.hasTextLayer`). The rule is a character count, never a model decision.
  The result is `book_text.has_text_layer`; when false the book's status becomes `NO_TEXT_LAYER`, the later local stages
  still run (the PDF may have page labels or an outline) and the book page explains that it cannot be searched.
- **Margin tokens.** While extracting, the page-number candidate of the top and bottom 8 % of the page is stored in
  `book_page.header_token` / `footer_token`; `PAGE_LABELS` works from these, see [printed-pages.md](printed-pages.md).

## Cover backfill

Books catalogued before covers existed (or whose page 1 failed to render at upload) have no `book_image` rows. The
`COVER` stage has no predecessor and calls `CoverService.ensureCover`: nothing when a cover exists, otherwise page 1 is
rendered like at upload and stored with the thumbnail, and the grid card is refreshed. A page that cannot be rendered
still ends the stage `DONE` ("the book has no cover"). Because existing books get jobs at startup, the backfill reaches
them after an upgrade.

## Rules

- The extraction MUST NOT call a model.
- A change to PDFBox settings or `normalise` MUST change `EXTRACTOR_VERSION`. Reason: stored text and offsets must be
  attributable to the algorithm that produced them.
- Pages MUST be written in order, one batch at a time. Reason: bounded memory for 2,000-page books.
