# Printed page labels

The `PAGE_LABELS` stage: the printed page number of each PDF page, from the PDF's own labels or inferred from headers
and footers, and how `GET /api/books/{id}/pages` serves them. Modules `processing` and `catalog`.

## Code locations

- `processing/internal/PageLabelsStage` - decides and stores; `PrintedPageFitter` - the inference;
  `PdfTextExtractor.PageNumberTokens` - which words count as page numbers; `InferredPageLabels` - serves the stored
  labels to the catalog.
- `catalog/PageLabelService` (`get`, `pdfLabels`), `catalog/PageLabelProvider` (the port), `catalog/PageLabelSource`.
- Tests: `PrintedPageFitterTest`, `PipelineRunsLocalStagesIT`, `PageLabelsEndpointIT`.

## Decision order

1. The PDF's `/PageLabels` tree when it yields at least one label (`PageLabelService.pdfLabels`): source
   `PDF_PAGE_LABELS`.
2. Otherwise numbers read from the page margins: source `HEADER_FOOTER`.
3. Otherwise none: source `NONE`, every label null.

A fourth source is written by `SECTION_MAP`, not by this stage: when the book has no labels at all and its contents
fit one page offset, the pages the offset covers get `TOC_OFFSET` labels (see
[toc-and-sections.md](toc-and-sections.md)), so the reader and citations show printed pages. A better source replaces
them: this stage clears the labels of a new run first, and `SECTION_MAP` never overwrites another source.

The result is stored in one transaction with the job's completion, on the pages of the active generation
(`book_page.printed_label`, `label_source`) and per book (`book_text.label_source`, set only when the stage finished).
A new extraction (a new generation) starts without labels and runs the stage again only through a retry.

## Inference (`PrintedPageFitter`)

Input: per page every candidate found in the top and bottom 8 % of the page (`book_page.header_tokens` and
`footer_tokens`: an arabic number of up to 4 digits or a roman numeral in one case, as the first or last word of any line
there, edge punctuation such as `- 12 -` ignored). A footnote line ("... p. 107") adds candidates beside the real footer
number; they vote for different offsets and never reach the 5 supporting pages, so the consistent sequence wins.
Candidates are grouped by kind (arabic, lower roman, upper roman) and offset (`value - pdfPage`). Pages of one group form a run while
consecutive supporting pages are at most 3 apart (so an unnumbered chapter opening does not split a run). A run needs at
least 5 supporting pages. Pages inside an accepted run, including the unnumbered ones, get the label the run implies;
a run overlapping a stronger run is dropped; pages outside every run stay null. A label is never guessed outside a run,
because it would become a wrong citation.

Two refinements, both conservative. **Bridging:** two accepted runs of the same kind and offset are joined, and the
pages between them labelled, when no page in the gap carries a candidate of any other group (a plate section without
numbers inside a continuing numbering); a contradicting number in the gap, or different offsets, keeps the gap null.
**Spreads:** a margin with two numbers ("24 25", one PDF page showing two printed pages) yields two candidates per page
whose offsets change with every page, so no run forms and the pages stay null; the stage never guesses one number.

## Serving labels

`GET /api/books/{id}/pages` asks every `PageLabelProvider` and falls back to reading the PDF. `InferredPageLabels` answers
once `PAGE_LABELS` finished for the book; before that, and for a book that was never processed, the answer is the PDF's
own labels (or `NONE`), so a reader opened before the stage finished sees the PDF's labels, and one opened after sees the stored ones. The response shape and
the damaged-tree handling are in [../catalog/file-streaming.md](../catalog/file-streaming.md).

## Rules

- Inferred labels MUST NOT be reported as `PDF_PAGE_LABELS`. Reason: the source tells a client how far to trust a label.
- `catalog` MUST NOT depend on `processing`: new label sources implement `PageLabelProvider` in their own module.
- A run MUST NOT be accepted with fewer than 5 supporting pages. Reason: a stray number in a header is not numbering.
