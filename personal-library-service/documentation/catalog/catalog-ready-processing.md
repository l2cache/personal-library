# Catalog-ready processing

What happens during `POST /api/books` after the PDF is stored, until the book is visible in the catalog: local
extraction, cover, identification, the `BookCatalogued` event. Module `catalog`. The upload rules and rejection codes
are in [upload-eligibility.md](upload-eligibility.md); the entities in [book-aggregate.md](book-aggregate.md).

## Code locations

- `catalog/UploadService` - orchestration (one transaction); `UploadMetadata` - what the owner supplies.
- `catalog/PdfExtractor` -> `LocalExtraction` - the local, model-free part.
- `catalog/BookIdentifier`, prompt `src/main/resources/prompts/catalog/identify-book.md` with the schema
  `prompts/schemas/identify-book.json`, stub answer `IdentifyBookStubResponder`.
- `catalog/IdentificationMerge` (+ `IdentificationCandidate`) - precedence of the sources.
- `catalog/BookCatalogued` (event), `BookCataloguedLogger` (its only listener so far).

## Flow

Inside the upload transaction, after eligibility:

1. **Local extraction** (`PdfExtractor`, from the local copy, temp-file-only PDFBox cache): the info dictionary, whether
   the PDF declares `/PageLabels` and an outline, the text of the first 6 and the last 4 pages (not overlapping, each
   block cut at 12,000 characters), page 1 rendered as a PNG 600 px wide (the crop box decides the height, rotation is
   honoured) and a 200 px thumbnail. A page that cannot be read or rendered never fails the upload: the text is empty
   or the book has no cover (`hasCover=false`, `GET .../cover` answers `404 COVER_NOT_FOUND`).
2. **Identification** by the model, only when the owner did not supply both title and authors
   (`IdentificationMerge.needsModel`). The prompt gets the file name, page count, PDF properties, the first and last
   pages' text and the owner's values as fixed facts. The call is logged with purpose `IDENTIFY_BOOK` and the book id.
   When title and authors are supplied there is no call at all.
3. **Merge** (`IdentificationMerge.merge`): per field the owner's value wins (`USER`), then the model's (`MODEL`), then
   the PDF properties (`PDF_METADATA`); the title falls back to the file name (`FILENAME`). A PDF title that looks like a
   tool artefact (`untitled`, `Microsoft Word - ...`, a file name) is ignored. The PDF author property is split on `;`,
   `&`, `and`.
4. The book row (with authors, tags, indexing plan and `catalogReadyAt`), both images and the event are written, then the
   transaction commits and the response is `201`.

Failure rules: a failed model call fails the upload with the model layer's error (the transaction rolls back, nothing is
stored; the call stays in the call log). The owner can avoid the call by supplying title and authors. Invalid metadata
(`tocPages` malformed or beyond the last page, unknown `indexingMode`) is `400 UPLOAD_INVALID_METADATA`; malformed text is
rejected before the file is stored, a page beyond the page count after it (and rolls back).

## Metadata parts of the upload

Form fields next to `file` (springdoc lists them as query parameters, the server reads them from the multipart body):
`title`, `authors` (repeat the field), `tocPages` (`5-8, 12`, PDF pages), `tags` (repeat), `indexingMode`
(`SYNC` default, or `BATCH`). They are stored in the book (`indexing_mode`, `toc_pages`, user tags); nothing reads the
indexing plan yet except the `BookCatalogued` event, which carries the mode.

## Event

`BookCatalogued(bookId, indexingMode)` is published with `ApplicationEventPublisher` inside the upload transaction.
Spring Modulith's JDBC event publication registry (`event_publication`) stores it in that transaction, so it exists exactly
when the book exists; the `@ApplicationModuleListener` runs after commit and marks the publication complete. A listener
that fails leaves the publication incomplete for resubmission. Other modules react through this event, not through calls
into `catalog`.

## Rules

- The model call MUST run with the upload transaction suspended (`UploadService.identify` uses
  `PROPAGATION_NOT_SUPPORTED`). Reason: the model layer writes the prompt revision in the caller's transaction but the
  call-log row in its own, so inside the upload transaction the row would reference an uncommitted revision and fail.
- The cover MUST be stored in `book_image`, never only in the cache. Reason: covers are durable data.
- Local extraction MUST NOT call a model, and a rendering or text failure MUST NOT reject the upload.
- Supplied title and authors MUST skip the model; a single supplied field still asks the model for the rest.

## Known limits

- The prompt receives no image: the model layer takes text only, so for a PDF without a text layer identification relies on
  the file name and the PDF properties (the prompt says so).
- Covers are PNG (not WebP).

## How to add an identification field

Add the column and its `_source` column in a migration, extend `Identification`, `IdentField`,
`IdentificationCandidate`, the schema `identify-book.json`, `BookIdentifier.parse`, `BookDetail`, and bump the prompt
`version`.
