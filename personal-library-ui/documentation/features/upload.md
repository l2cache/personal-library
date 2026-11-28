# Upload

Adding PDFs, with optional details. Code in `src/features/upload`; the library page that hosts the dialog is described
in [library-grid.md](library-grid.md).

## Code locations

- `features/upload/UploadDialog.tsx` - modal: file input, optional details, progress bar, the identifying phase, success
  and error alerts.
- `features/upload/uploadMessages.ts` - problem code to readable message.
- `api/client.ts` - `api.uploadBook(file, metadata, { onProgress, onSent, signal })`, `UploadMetadata` (the generated
  type), `bookFileUrl`, `ApiProblem`; `shared/format.ts` - `formatBytes`.
- Tests: `UploadDialog.test.tsx`, `UploadDialogMetadata.test.tsx`, Playwright `e2e/upload.spec.ts`,
  `e2e/catalog.spec.ts`.

## Behaviour

- `LibraryPage` opens the dialog from "Add book".
- `UploadDialog` enables Upload once a file is chosen. Besides the file it has optional fields: Title, Authors (tags
  input, Enter adds a name), Table of contents pages (PDF pages such as `5-8, 12`), Tags (tags input) and Indexing mode (its description says that in batch mode the tag and category decisions still run online, about 4 small calls)
  (a select: synchronous by default, ready for questions in minutes at full price; or batch, cheaper (figures per vendor from `batchSavings.ts`: Anthropic and OpenAI about half, Voyage about a third), ready within a
  day; its description says the book is readable either way and the mode can be changed later on the book page). The upload is `multipart/form-data`: the part `file` plus the JSON part `metadata`
  (`{title, authors, tocPages, tags, indexingMode}`, empty values left out), so a name with a comma stays one name. The
  Authors and Tags inputs add a value only on Enter (`splitChars={[]}`); typing "Knuth, Donald" gives one author. It is sent
  with `XMLHttpRequest` (not `fetch`) because only XHR reports upload progress. Leaving title and authors empty lets
  the service identify the book with the model; supplying both makes it use them as typed.
- Phases: while the bytes are sent the dialog shows the progress bar and Cancel; once they are all sent (`onSent`, the
  XHR `upload.onload`) the book is stored and the service identifies it, and the dialog shows
  `data-testid="upload-identifying"` ("Identifying the book ... The PDF is already stored") and the button reads Close.
- On success the `books` query is invalidated and the dialog shows `data-testid="upload-success"` (file name, pages)
  and `data-testid="upload-identified"` ("Catalogued as “title” by authors"). When the model could not identify the book
  (`identificationState` `FALLBACK`) it also shows `data-testid="upload-fallback"` with a link to the book page, where the
  identification can be retried. On failure it shows `data-testid="upload-error"` and stays open so another file can be
  chosen.
- Cancel while the bytes are being sent aborts the request (`AbortController` to `XMLHttpRequest.abort()`), clears the
  dialog and closes it; closing the dialog any other way (Escape, the close icon) does the same. The service then loses
  the connection, rolls its upload transaction back and keeps no large object. During identification the button is Close:
  the request is left to finish, the book stays in the library and appears in the grid when identification ends.
- Rejections arrive as `application/problem+json`; `api/client.ts` turns them into `ApiProblem` (status, `code`,
  detail, all properties). `uploadErrorMessage` maps the codes `UPLOAD_NOT_PDF`, `UPLOAD_TOO_LARGE`,
  `UPLOAD_TOO_MANY_PAGES`, `UPLOAD_ENCRYPTED`, `UPLOAD_DUPLICATE`, `UPLOAD_MISSING_FILE` and `NETWORK_ERROR` to text,
  adds the service detail to `UPLOAD_INVALID_METADATA` (for example which page is out of range) and falls back to the
  service detail for any other code.
## Rules

- A new service rejection code MUST get a message in `uploadMessages.ts` and a row in `UploadDialog.test.tsx`.
- The limits quoted in the messages and in the dialog hint (200 MiB, 2,000 pages) mirror the service defaults; change
  them together.
- The nginx proxy accepts bodies up to 210 MB for `/api/` (see [../build/toolchain.md](../build/toolchain.md)).
