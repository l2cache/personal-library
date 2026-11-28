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

The result is stored per page (`book_page.printed_label`, `label_source`) and per book (`book_text.label_source`, set only
when the stage finished).

## Inference (`PrintedPageFitter`)

Input: per page the candidates found in the top and bottom 8 % of the page (an arabic number of up to 4 digits or a
roman numeral in one case, as the first or last word of a line, edge punctuation such as `- 12 -` ignored). Candidates are
grouped by kind (arabic, lower roman, upper roman) and offset (`value - pdfPage`). Pages of one group form a run while
consecutive supporting pages are at most 3 apart (so an unnumbered chapter opening does not split a run). A run needs at
least 5 supporting pages. Pages inside an accepted run, including the unnumbered ones, get the label the run implies;
a run overlapping a stronger run is dropped; pages outside every run stay null. A label is never guessed outside a run,
because it would become a wrong citation.

## Serving labels

`GET /api/books/{id}/pages` asks every `PageLabelProvider` and falls back to reading the PDF. `InferredPageLabels` answers
once `PAGE_LABELS` finished for the book; before that, and for a book that was never processed, the answer is the PDF's
own labels (or `NONE`), so a reader opened early sees the PDF labels and later the inferred ones. The response shape and
the damaged-tree handling are in [../catalog/file-streaming.md](../catalog/file-streaming.md).

## Rules

- Inferred labels MUST NOT be reported as `PDF_PAGE_LABELS`. Reason: the source tells a client how far to trust a label.
- `catalog` MUST NOT depend on `processing`: new label sources implement `PageLabelProvider` in their own module.
- A run MUST NOT be accepted with fewer than 5 supporting pages. Reason: a stray number in a header is not numbering.
