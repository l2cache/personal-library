# File streaming and page labels for the reader

How the original PDF is served to the integrated reader, and the page-label endpoint it uses. Module `catalog`.

## Code locations

- `catalog/web/BookController` - `GET /api/books/{id}/file` (Range, validators) and `GET /api/books/{id}/pages`.
- `catalog/PageLabelService` - reads `/PageLabels`; `catalog/PageLabels`, `catalog/PageLabelSource` - result types;
  `catalog/web/PageLabelsResponse` - the response.
- Tests: `DownloadRangeIT`, `RangeParsingTest`, `PageLabelsEndpointIT` (PDFs from `TestPdfFactory`: label ranges with
  styles, prefix and start offset, and damaged label trees).

## Range semantics

The reader (pdf.js) opens a PDF of any size by asking for byte ranges instead of downloading it: first the end of the
file (cross-reference table), then the chunks of the pages being shown. The endpoint therefore:

- always sends `Accept-Ranges: bytes`, `Content-Length` and the quoted SHA-256 as `ETag`;
- answers one `Range` (`a-b`, `a-`, `-n`) with `206`, `Content-Range` and exactly the requested bytes, read from the
  large object with a seek (never through the cache, never the whole file); an unsatisfiable range is
  `416 RANGE_NOT_SATISFIABLE`; several ranges or a mismatching `If-Range` give the whole file with `200`;
- gives `304` for a matching `If-None-Match`.

A request without `Range` is a full `200` stream. Browsers or pdf.js may open such a request and cancel it; the
service stops writing when the client disconnects, so only the bytes already sent are read from PostgreSQL.

## Page labels: `GET /api/books/{id}/pages`

Returns `{ source, labels }`. `labels` has one entry per PDF page (index 0 is PDF page 1), the printed label such as
`xii` or `5`, or `null` for a page without a label. `source` is `PDF_PAGE_LABELS` when the PDF's `/PageLabels` tree
gives at least one non-empty label, otherwise `NONE` (all entries `null`). `404 BOOK_NOT_FOUND` for an unknown book.

The labels are read with PDFBox from a local copy of the PDF ([../storage/cache.md](../storage/cache.md)). The first
call for a book materialises the PDF into the cache (a copy of the whole file); later calls reuse that copy while it
is still cached. The result itself is not stored, so every call opens and parses the document; the UI therefore asks
once per book and keeps the answer.

A damaged `/PageLabels` tree (no entry at all, wrong types, a node that lists itself as a kid) yields `source: NONE`
with all labels `null`, not an error. The tree is checked by `PageLabelService.hasLabelEntry` before PDFBox reads it,
because PDFBox invents a default decimal range (1, 2, 3, ...) for a tree that yields nothing.

## Rules

- `source` MUST name where the labels came from (`PDF_PAGE_LABELS` or `NONE`) and `labels` MUST have one entry per PDF
  page. Reason: a client can tell real labels from absence without guessing, whatever produced them.
- A label tree PDFBox invents (default range) MUST NOT be reported as `PDF_PAGE_LABELS`.
- The file endpoint MUST keep reading from the large object, not the cache. Reason: the reader's first request must
  not wait for a copy of a 200 MiB file to be materialised.
