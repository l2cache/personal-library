# Upload and eligibility

How a PDF becomes a book, which files are rejected, and the API around it. Module `catalog`.

## Code locations

- `catalog/UploadService` - the upload flow; `catalog/EligibilityPolicy` - the rules; `catalog/UploadProperties` - the
  limits; `catalog/UploadRejectedException` - rejection reasons and codes.
- `catalog/Book` (aggregate root, table `book`, migrations `V3__book.sql`, `V4__book_version.sql`),
  `catalog/internal/BookRepository` (Spring Data JDBC), `catalog/BookService` (queries).
- `catalog/web/BookController` - the endpoints; `catalog/web/BookDetail` - the response.

## Flow of `POST /api/books` (multipart part `file`, optional JSON part `metadata`)

The first transaction (`TransactionTemplate` in `UploadService`):

1. Declared content type and declared size are checked; the first 5 bytes must be `%PDF-`.
2. The stream is copied into a large object with SHA-256 and byte counting (`PdfBlobStore.store`, see
   [../storage/pdf-large-objects.md](../storage/pdf-large-objects.md)); exceeding the limit aborts the copy.
3. A local copy is materialised from the large object ([../storage/cache.md](../storage/cache.md)) and PDFBox opens
   it with a temp-file-only stream cache (`EligibilityPolicy.inspect`): page count, password check.
4. Local extraction and cover; the `book` row is inserted with the best local identification
   (`indexing_status = PENDING`, state `PENDING`, `catalog_ready_at` null) and the transaction commits. The model step
   and a second transaction then make the book catalog-ready; see
   [catalog-ready-processing.md](catalog-ready-processing.md).

Any rejection throws before the commit, so the large object disappears with the rollback and the cached copy is
discarded. A failure of the model does not reject the upload (the book is catalog-ready with `FALLBACK`). The response is
`201` with `BookDetail`, an `ETag` (`"<version>-<digest>"`) and a `Location` header. The multipart parser spools the part to a
temporary file (threshold 64 KB), so the request itself is not held in memory either.

## Eligibility

| Rule | Limit | Code (HTTP) |
|---|---|---|
| Content type `application/pdf`, `application/x-pdf` or generic `application/octet-stream` (or absent), `%PDF-` magic, and PDFBox can parse it | - | `UPLOAD_NOT_PDF` (415) |
| Size in bytes | `personal-library.upload.max-bytes`, default 209,715,200 (200 MiB), inclusive | `UPLOAD_TOO_LARGE` (413) |
| Page count | `personal-library.upload.max-pages`, default 2000, inclusive | `UPLOAD_TOO_MANY_PAGES` (422) |
| Needs a user password to open | - | `UPLOAD_ENCRYPTED` (422) |
| Metadata the service cannot use: malformed or out-of-range `tocPages`, unknown `indexingMode` | - | `UPLOAD_INVALID_METADATA` (400) |
| SHA-256 already stored | - | `UPLOAD_DUPLICATE` (409), problem property `existingBookId` (also when a concurrent identical upload wins the race: the loser is looked up after its rollback) |

A PDF protected only by an owner password (permissions) opens with an empty password and is accepted.
`spring.servlet.multipart.max-file-size` and `max-request-size` are 256 MB, above the eligibility limit, so the
service normally answers with its own code; if the parser limit trips anyway, `ProblemExceptionHandler` maps it to
`UPLOAD_TOO_LARGE`. A missing `file` part is `400 UPLOAD_MISSING_FILE`. A PDF without pages is `UPLOAD_NOT_PDF` with the message "The PDF has no pages"; a failure to read the local copy is a server error (500), not a rejection.

## Rules

- Limits MUST stay inclusive and configurable through `UploadProperties`; a boundary change needs a matching change in
  `EligibilityPolicyTest` and `ExactLimitUploadIT`.
- An upload MUST stay one transaction; do not commit the large object before the PDF is inspected. Reason: a rejected
  file must leave no large object (`RejectedUploadLeavesNoLargeObjectIT`).
- The stored original file name has any directory part removed (`book.pdf` when nothing is left); it feeds
  `Content-Disposition`.

## Other endpoints

| Endpoint | Behaviour |
|---|---|
| `GET /api/books?cursor=&limit=&sort=&q=...` | Catalog-ready books as grid lines, one page of `limit` (default 48, at most 200) as `{items, nextCursor}`; `nextCursor` (opaque, null on the last page) goes back as `cursor`; criteria and sorting: [catalog-search.md](catalog-search.md); `400 CURSOR_INVALID`, `400 LIMIT_INVALID` |
| `GET /api/books/{id}` | One book (`BookDetail`) with `Cache-Control: no-cache` and an `ETag` that validates the whole representation, so `If-None-Match` gives 304 only while nothing in the answer changed (the indexing status and the cover change without a new version); the ETag is `"<version>-<digest>"`, see [book-aggregate.md](book-aggregate.md); `404 BOOK_NOT_FOUND` |
| `PATCH /api/books/{id}` | Metadata correction, see [book-aggregate.md](book-aggregate.md); optional `If-Match` with the `ETag` of the book |
| `POST /api/books/{id}/identification` | Identifies the book again in any state; answers `{book, outcome, message, callId}`, see [catalog-ready-processing.md](catalog-ready-processing.md); `404 BOOK_NOT_FOUND`, `409 BOOK_IDENTIFICATION_IN_PROGRESS` |
| `GET /api/books/{id}/cover?size=full\|thumb` | The PNG cover (fitted into 600 x 1200 px, default `full`) or thumbnail (200 x 400 px), read from PostgreSQL; `400 COVER_SIZE_INVALID`, `404 COVER_NOT_FOUND` (no cover could be rendered). Covers never change: the `ETag` is the id of the stored image, `If-None-Match` gives 304, `Cache-Control: public, max-age=31536000, immutable` |
| `GET /api/books/{id}/pages` | Printed page labels, see [file-streaming.md](file-streaming.md) |
| `GET /api/books/{id}/file[?download=true]` | The original PDF streamed from the large object, never through the cache. `inline` disposition by default, `attachment` with `download=true`. `ETag` is the quoted SHA-256 (`If-None-Match` gives 304). `Accept-Ranges: bytes`; one `Range` (`a-b`, `a-`, `-n`) gives `206` with `Content-Range`, an unsatisfiable range gives `416 RANGE_NOT_SATISFIABLE` with `Content-Range: bytes */size`; several ranges, or an `If-Range` that does not match the ETag, return the whole file (details: [file-streaming.md](file-streaming.md)) |

`BookDetail` fields: the file facts (id, originalFilename, pageCount, sizeBytes, sha256, createdAt), readiness
(indexingStatus, catalogReadyAt, version), identification with provenance (title, subtitle, authors, edition, publisher,
publicationYear, isbn, language, description, `sources`) and its outcome (identificationState `PENDING`, `IDENTIFIED`,
`SUPPLIED` or `FALLBACK`, identificationFailure, identificationCallId), the indexing plan (indexingMode, tocPages)
and hasCover.
The OpenAPI
convention (every field required unless `@Schema(nullable = true)`) applies; see
[../architecture/modules.md](../architecture/modules.md).

## Tests

Test PDFs come from `TestPdfFactory` (hand-written PDFs, padded to an exact size by an unreferenced stream object,
plus PDFBox for encrypted files); no PDFs are committed. `ExactLimitUploadIT` (tag `large`) runs in the
`largeFileTest` task, see [../build/build-and-run.md](../build/build-and-run.md).
