# Upload and book list

Adding PDFs and the plain list of uploaded books. Code in `src/features/upload` and `src/features/library`.

## Code locations

- `features/upload/UploadDialog.tsx` - modal: file input, progress bar, success and error alerts.
- `features/upload/uploadMessages.ts` - problem code to readable message.
- `features/library/LibraryPage.tsx` - "Add book" button, empty state, table of books, Download links;
  `features/library/useBooks.ts` - query `['books']`.
- `api/client.ts` - `api.uploadBook`, `api.books`, `bookFileUrl`, `ApiProblem`; `shared/format.ts` - `formatBytes`.
- Tests: `UploadDialog.test.tsx`, `LibraryPage.test.tsx`, Playwright `e2e/upload.spec.ts`.

## Behaviour

- `LibraryPage` opens the dialog from "Add book". It shows "No books yet" for an empty library, otherwise a table
  (`data-testid="book-list"`) with file name, pages, size and a Read link (opens the reader, see
  [reader.md](reader.md)) and a Download link
  (`/api/books/{id}/file?download=true`, the browser saves the original PDF).
- `UploadDialog` enables Upload once a file is chosen. The upload is `multipart/form-data` with the single part
  `file`, sent with `XMLHttpRequest` (not `fetch`) because only XHR reports upload progress. On success the `books`
  query is invalidated and the dialog shows `data-testid="upload-success"`; on failure it shows
  `data-testid="upload-error"` and stays open so another file can be chosen.
- Cancel is enabled while an upload runs: it aborts the request (`AbortController` to `XMLHttpRequest.abort()`),
  clears the dialog and closes it; closing the dialog any other way (Escape, the close icon) does the same. The
  service then loses the connection, rolls its upload transaction back and keeps no large object.
- Rejections arrive as `application/problem+json`; `api/client.ts` turns them into `ApiProblem` (status, `code`,
  detail, all properties). `uploadErrorMessage` maps the codes `UPLOAD_NOT_PDF`, `UPLOAD_TOO_LARGE`,
  `UPLOAD_TOO_MANY_PAGES`, `UPLOAD_ENCRYPTED`, `UPLOAD_DUPLICATE`, `UPLOAD_MISSING_FILE` and `NETWORK_ERROR` to text
  and falls back to the
  service detail for any other code.

## Rules

- A new service rejection code MUST get a message in `uploadMessages.ts` and a row in `UploadDialog.test.tsx`.
- The limits quoted in the messages and in the dialog hint (200 MiB, 2,000 pages) mirror the service defaults; change
  them together.
- The nginx proxy accepts bodies up to 210 MB for `/api/` (see [../build/toolchain.md](../build/toolchain.md)).
