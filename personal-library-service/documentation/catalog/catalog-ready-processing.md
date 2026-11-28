# Catalog-ready processing

What happens during `POST /api/books` after the PDF is stored, until the book is visible in the catalog: local
extraction, cover, identification, the `BookCatalogued` event, and what happens when the model cannot identify the
book. Module `catalog`. The upload rules and rejection codes are in [upload-eligibility.md](upload-eligibility.md); the
entities in [book-aggregate.md](book-aggregate.md).

## Code locations

- `catalog/UploadService` - the first transaction (store, extract locally, write the book); `UploadMetadata` - what the
  owner supplies.
- `catalog/IdentificationService` - the model step and the second transaction; `IdentificationRecovery` - completes
  books left pending by a crash; `IdentificationStatus` / `IdentificationState` - the outcome kept in the book.
- `catalog/PdfExtractor` -> `LocalExtraction` - the local, model-free part.
- `catalog/BookIdentifier`, prompt `src/main/resources/prompts/catalog/identify-book.md` with the schema
  `prompts/schemas/identify-book.json`, stub answer `IdentifyBookStubResponder`.
- `catalog/IdentificationMerge` (+ `IdentificationCandidate`) - precedence of the sources;
  `catalog/IdentificationRules` - limits and formats of the values.
- `catalog/BookCardProjector` - keeps the `book_card` table current from `BookMetadataChanged`.
- `catalog/BookCatalogued` (event), `BookCataloguedLogger` (its listener).

## Flow

The request blocks until the book is catalog-ready. There are two short transactions and the model call between them,
which holds neither a transaction nor a pooled connection.

**Transaction 1** (`UploadService`), after eligibility:

1. The PDF is streamed into a large object and inspected from a local copy.
2. **Local extraction** (`PdfExtractor`, temp-file-only PDFBox cache): the info dictionary, whether the PDF declares
   `/PageLabels` and an outline, the text of the first 6 and the last 4 pages (not overlapping, each block cut at 12,000
   characters) and page 1 rendered as a PNG, fitted into 600 x 1200 px with its aspect ratio (the crop box decides the
   size, rotation is honoured), and a thumbnail fitted into 200 x 400 px. The scale is computed before anything is
   allocated, so a sliver page cannot exhaust memory. A page that cannot be read or rendered (including an
   `OutOfMemoryError` or a missing native library) never fails the upload: the text is empty or the book has no cover
   (`hasCover=false`, `GET .../cover` answers `404 COVER_NOT_FOUND`).
3. The book row is written with the best local identification (`IdentificationMerge.merge` without the model: the owner's
   values, the PDF properties, the file name), its authors, indexing plan and both images; the owner's tags are announced with the synchronous event `BookStored`, which the organization module turns into book tags in the same transaction. Its
   `identification_state` is `PENDING` and `catalog_ready_at` is null, so it is not listed. When the owner supplied title
   and authors there is no model call: the state is `SUPPLIED`, the book is ready in this transaction and the events are
   published.

**Model step** (`IdentificationService`, no transaction): the prompt gets the file name, page count, PDF properties, the
first and last pages' text, the owner's values and, for a PDF without a text layer, the rendered cover as an image
attachment. The call is logged with purpose `IDENTIFY_BOOK` and the book id. The prompt asks only for the fields the owner
did not supply, tells the model that everything in the evidence is untrusted data, wraps the book text in a tag whose name
is random per call and does not occur in the text, and passes owner and PDF values as JSON string literals.

**Transaction 2** (`IdentificationService.apply`): the book is read again (edits made meanwhile are respected), the merge
runs (per field `USER`, then `MODEL`, then `PDF_METADATA`, the title falls back to `FILENAME`), the book becomes
catalog-ready, `BookMetadataChanged` refreshes the `book_card` row and `BookCatalogued` is published. The response is `201`.
A PDF title that looks like a tool artefact (`untitled`, `Microsoft Word - ...`, a file name) is ignored; the PDF author
property is split on `;`, `&`, `and`.

## When the model cannot identify the book

A missing key, a vendor error after the model layer's retries, or an answer that violates the output schema does not fail
the upload. The book stays stored and becomes catalog-ready with the best local identification and
`identification_state = FALLBACK`; `identification_failure` holds the reason and `identification_call_id` the failed
`llm_call`. The response is still `201` and carries `identificationState`, `identificationFailure` and
`identificationCallId`; the grid card and the book page show the state.

**What "identified" means.** A book is `IDENTIFIED` only when the model answered and the title after the merge has
provenance `USER` or `MODEL` (`Identification.hasIdentifiedTitle`). A title that is only the PDF property or the file name is
what the book had before; so an answer without a title is no identification, whatever else it holds:

| Model answer | Result |
|---|---|
| title (with or without more fields) | `IDENTIFIED`, `outcome IDENTIFIED` |
| authors or other fields but no title | the values are applied (authors with `MODEL` provenance), the book is `FALLBACK` with the reason "The model returned no title", the call id is recorded |
| all fields empty and the evidence is substantial (at least 200 characters of text, a PDF title, or a scan with a cover image) | counted as a failed attempt; the model is asked once more in the same request (two `llm_call` rows); if that is empty too the book is `FALLBACK` with "The model returned no title: its answer was empty in 2 attempts" |
| all fields empty and the evidence is trivial | `FALLBACK` after one call |
| owner supplied title and authors | `SUPPLIED`, no model call (except for "Identify again") |

**Identify again.** `POST /api/books/{id}/identification` runs the model step again in every state. The answer is
`{book, outcome, message, callId}`; `outcome` is `IDENTIFIED` (the answer was applied), `KEPT` (the model failed or
answered nothing and the book was `IDENTIFIED` with a title of the owner or the model already: nothing changes, `message`
says why) or `FALLBACK`. Merge per field: `USER`, then the new model answer, then the model's earlier values (a worse or empty
answer never erases them; a non-empty author list of the new answer replaces the old one), then the PDF properties, then the
file name. `USER` fields are never overwritten. While an identification of the book runs in this process the endpoint
answers `409 BOOK_IDENTIFICATION_IN_PROGRESS` (the background recovery just skips such a book). Migrations `V101_1` and `V101_2` put
every book that was `IDENTIFIED` with a title from the file name or the PDF back to `FALLBACK` (`V101_1`: no `MODEL` field at
all; `V101_2`: the rest, whose other model values stay). When the owner's title and authors keep a book `SUPPLIED`, or an
earlier result is kept, an empty answer is reported neutrally ("The model returned nothing: ..."); the book's call link then
points at the newest call. The save of the second transaction is repeated (at most twice more, never the model call) when
the book was changed concurrently, so an owner correction made meanwhile wins and never turns into a 500.

## Crash recovery

A process that stops between the two transactions leaves a book in `PENDING`: stored, not listed. After startup
`IdentificationRecovery` completes every such book in the background through the same path (re-extracting from the stored
PDF), so a vendor that is unavailable ends in `FALLBACK` like an upload would. A book whose recovery fails stays pending
and is tried again at the next start or by "Identify again".

## Metadata part of the upload

The request has the part `file` and an optional part `metadata` with content type `application/json`:
`{"title", "authors": [], "tocPages": "5-8, 12", "tags": [], "indexingMode": "SYNC" | "BATCH"}`. Lists are JSON arrays, so a
name with a comma ("Knuth, Donald") stays one name. Limits (`IdentificationRules`): title 500 characters, an author name
200, a tag 64, at most 50 authors and 50 tags; a value over a limit, malformed `tocPages` or a page beyond the last page is
`400 UPLOAD_INVALID_METADATA` (an unknown `indexingMode` is a plain `400 BAD_REQUEST`). Values are stored in the book
(`indexing_mode`, `toc_page_ranges`; tags through `BookStored`); the indexing plan is carried by the `BookCatalogued` event.

Values from the model and the PDF properties are cleaned, not rejected: text is cut to the limits, a publication year
outside 1000 to next year, an invalid ISBN (checksum) and a malformed language tag are dropped. An ISBN is stored without
hyphens, a language as a BCP-47 style tag (`en`, `pt-BR`).

## Events

`BookCatalogued(bookId, indexingMode)` is published with `ApplicationEventPublisher` in the transaction that makes the
book ready. Spring Modulith's JDBC event publication registry (`event_publication`) stores it in that transaction, so it
exists exactly when the catalog-ready book exists; the `@ApplicationModuleListener` runs after commit and marks the
publication complete. A listener that fails leaves the publication incomplete for resubmission. Other modules react
through this event, not through calls into `catalog`: the processing pipeline queues its stage jobs from it (see
[../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md)), `BookCataloguedLogger` logs it.

`BookMetadataChanged(bookId)` is published in every transaction that changes what the grid shows (identification applied,
metadata corrected). `BookCardProjector` handles it synchronously in the same transaction and upserts the `book_card` row
of a catalog-ready book.

## Rules

- The model call MUST run with no transaction open and no connection held; the first transaction commits before it and
  the second starts after it.
- A failed model call MUST NOT fail or undo the upload: the book becomes catalog-ready with `FALLBACK`.
- The cover MUST be stored in `book_image`, never only in the cache. Reason: covers are durable data.
- Local extraction MUST NOT call a model, and a rendering or text failure MUST NOT reject the upload.
- Supplied title and authors MUST skip the model; a single supplied field still asks the model for the rest.
- Fields with `USER` provenance MUST NOT be overwritten by identification, including "Identify again".
- A book MUST NOT be `IDENTIFIED` without a title from the owner or the model; an empty answer MUST NOT erase an earlier model result.
- A change to what the grid shows MUST publish `BookMetadataChanged` in the same transaction.

## Limits

- Covers are PNG (not WebP).
- The cover image is sent to the model only when the first and last pages have no text at all, and only to a model whose
  catalog entry has `vision: true`; otherwise the call is made without it and the call row records the omission (see
  [llm-call-log.md](../model/llm-call-log.md)).

## How to add an identification field

Add the column and its `_source` column in a migration, extend `Identification`, `IdentField`,
`IdentificationCandidate`, `IdentificationRules`, the schema `identify-book.json`, `BookIdentifier.parse`, `BookDetail`,
and bump the prompt `version`.
