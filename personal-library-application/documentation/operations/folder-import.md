# Folder import

`scripts/import-folder.ps1` loads the PDFs of a folder tree (for example `D:\library\HumbleBundleIT`) into the library
through the public API, one book at a time, and groups them in one manual collection per top-level directory. It is the
owner's tool for a large existing collection; it needs no API key (the application has no login).

**Cost.** Every uploaded book starts identification and indexing, which means model calls and money. The default pause
of 60 seconds between uploads spreads the load. Always start with `-DryRun`.

## Usage

```powershell
cd personal-library-application
.\scripts\import-folder.ps1 -Root D:\library\HumbleBundleIT -DryRun     # what would be created and uploaded; writes nothing
.\scripts\import-folder.ps1 -Root D:\library\HumbleBundleIT             # the real run; Ctrl+C at any time, run again to continue
```

| Parameter | Default | Meaning |
|---|---|---|
| `-Root` | required | The folder to import. The manifest lives in it. |
| `-BaseUrl` | `http://localhost:8080` | The UI proxy, the only published address of the API (the service port is not published). |
| `-DelaySeconds` | 60 | Pause after each new upload (not after a duplicate or a skipped file). `0` for tests. |
| `-IndexingMode` | service default | `SYNC` or `BATCH`, sent in the `metadata` part of every upload (see `catalog/catalog-ready-processing.md` of the service). |
| `-DryRun` | off | Lists collections, uploads and duplicate names (a GET of the collection list is the only call). No manifest, collection or upload. |
| `-MaxBooks` | unlimited | Stop after this many new uploads. |
| `-MaxSizeBytes` | 209715200 | Larger files are skipped without being sent; the service limit `personal-library.upload.max-bytes` is 200 MiB, inclusive (`catalog/upload-eligibility.md` of the service). |
| `-RetryDelays` | `10,30,60` | Seconds before each retry of a transient failure (three retries). |
| `-MaxConsecutiveFailures` | 3 | The run stops after this many different books failed in a row. |
| `-UploadTimeoutSeconds` | 900 | Longest time of one upload request. |

Exit code: 0 when the run reached its end or stopped by `-MaxBooks` (skipped files do not matter), 1 when it stopped on errors
(books failing in a row, a request the service refuses as a whole), 2 for invalid input or when another import of the same
root is running (`manifest.lock`, removed at the end).

## What a run does

1. Scans `-Root`: top-level directories alphabetically; inside each, every `*.pdf` (any depth, any case of the extension,
   so `PDF\` and `EPUB\` subfolders and files directly in the bundle all count), ordered by relative path. `.epub`, `.mobi`,
   `.zip`, `.prc` and every other file are ignored. PDFs directly in `-Root` belong to no directory: ignored, with a note.
2. Lists the file names that occur in more than one place (below).
3. Retries memberships that failed after an earlier upload.
4. Creates the collections of directories that have no collection record in the manifest.
5. For each PDF not yet done: skip when too large; SHA-256 (local); collection; upload or, for known content, no upload;
   membership; manifest record; pause.

Output: a line per book (`[12/686] Bundle/PDF/book.pdf -> UPLOADED <bookId>`; the position counts over every PDF of the
tree, files recorded in earlier runs first, so a rerun continues the numbering), then the counts, the remaining count, the
skipped and failed files, and the duplicate-name list again.

## Identity is the content

Two files are the same book only when their SHA-256 is equal. A file name says nothing: another bundle may hold another
edition under the same name, and the same book may sit under different names.

- A file whose hash is already in the manifest (uploaded from another path) is not sent again. Its book is added to the
  directory's collection and the path is recorded as `DUPLICATE` with the existing `bookId`; the log says
  `-> DUPLICATE <id> (same content as <other path>)`. If the owner deleted that book from the library meanwhile, the file is
  uploaded again, which starts indexing and costs money again.
- The service remains the fallback authority: `UPLOAD_DUPLICATE` (409, `existingBookId`) is recorded as `DUPLICATE` too
  (`(already in the library)`), which covers an interrupt between the upload and its record and books that were uploaded
  outside the script.
- **Duplicate names**: at the start, in `-DryRun` and in the summary the script lists every file name that occurs in more than
  one place, each path with the first 8 characters of its hash, and the verdict `same content` or `N different contents`. It
  hashes only those files (the manifest already knows the hash of files that are done).

## Manifest

`<Root>\manifest.jsonl`, append-only JSON Lines, UTF-8 without BOM. Every record is one line, written and flushed to disk
before the script goes on, so an interrupt can only damage the line being written. A line that does not parse (a truncated
last line) is ignored and reported; the next record starts on a new line. The file is read with shared access and appended
with a short bounded retry (up to about 10 seconds), so an editor, antivirus scanner or a dry run that has it open does not abort
a running import. A real run takes `manifest.lock` before it reads the manifest; a dry run takes no lock.

**Deleting the manifest** forgets everything: the next run sends every byte again. The service answers `UPLOAD_DUPLICATE` (409) for
each file, so no second book and no model call results, but the transfer and the pauses are paid again.

```json
{"type":"header","version":1,"at":"2026-12-01T20:00:00.000Z"}
{"type":"collection","dir":"Bundle","collectionId":"<uuid>","at":"..."}
{"type":"book","path":"Bundle/PDF/book.pdf","size":123456,"sha256":"<hex>","outcome":"UPLOADED","bookId":"<uuid>","collectionId":"<uuid>","member":true,"at":"..."}
{"type":"membership","path":"Bundle/PDF/book.pdf","collectionId":"<uuid>","bookId":"<uuid>","at":"..."}
```

- `path` is relative to the root with forward slashes; comparisons ignore case.
- `outcome` is `UPLOADED` (new book) or `DUPLICATE` (the library already had this content; `bookId` is the existing book). Nothing
  else is recorded: skipped files and failures leave no trace.
- `member` is false when the book is stored but its membership could not be added; a later `membership` record closes it.

## Rerun semantics

- **Done** means the manifest has a `book` record for the relative path. Everything else is looked at again: new files, files
  that failed, files that were skipped.
- **Skipped, not recorded**: a file over `-MaxSizeBytes` (checked locally, no upload call) and a file the service refuses
  (`UPLOAD_NOT_PDF`, `UPLOAD_TOO_MANY_PAGES`, `UPLOAD_ENCRYPTED`, `UPLOAD_TOO_LARGE`). Both are logged and listed in the summary.
  They are re-checked on every run (the size check costs nothing; a refused file is sent again), so a changed limit or a replaced
  file is picked up. They are not failures.
- **Failures**: a transient failure (no answer, timeout, 5xx, 429, 408, 401/403) is retried three times after 10, 30 and 60 seconds.
  A book that still fails is skipped for this run, not recorded, and retried by the next run. When three different books fail in a
  row (after their retries) the run stops with an error and exit code 1; a success resets the count, skipped files do not count.
  A failed membership (after a successful upload or for a known hash) counts as a failure of that book toward the three in a
  row, although the book itself is recorded. A 400 on the upload itself (the service refuses the request, for example an unusable `-IndexingMode`) stops the run at once.
- **Added books or directories**: only they are uploaded. **Deleted files** are never looked at again; nothing tracks deletions
  and nothing is removed from the library or a collection.
- **Interrupt after the upload and before the record**: the rerun gets `UPLOAD_DUPLICATE`, records `DUPLICATE` with the existing id
  and adds the membership, so no second book appears.
- **Pause**: only after an `UPLOADED` book and only when more files follow.
- **Ctrl+C** is honoured within a quarter of a second, also during an upload (the request is cancelled) and during the pause.
- Only one run per root at a time (`manifest.lock`; exit code 2 with "Another import ... is running", or the real error when the
  lock cannot be taken for another reason).
- `-DryRun` does not retry: with the stack down it prints that the collections cannot be listed and assumes none exist.
- `-Root` may be relative (resolved against the current directory). File names print as UTF-8.

## Collections

- One manual collection per top-level directory with at least one PDF, named like the directory (whitespace collapsed). A name
  over 100 characters is cut to its first 100 characters and trailing whitespace is removed; directories that end up with the
  same name (compared as the service compares: case and accents folded) share one collection.
- The collection of a directory is found by the recorded id first (so the owner may rename it), then by name (an existing
  collection with that name is adopted; a `COLLECTION_EXISTS` answer is handled the same way), and created otherwise.
- **Deleted collection**: not recreated by itself. It is created again only when a new book of that directory has to be added.
  Books imported earlier are not put into the new collection.
- **Membership** is `PUT /api/collections/{id}/books/{bookId}` (idempotent). When it fails after a successful upload the book is
  recorded with `member:false`, and the next run retries it first (the manifest says what is open, so no call per recorded book is
  needed at start). A membership whose book or collection is gone is dropped silently with a note.

## Tests

`scripts/import-folder.tests.ps1` (Pester 5 is not installed; a self-contained script): starts the isolated stub stack
`pl-e2e-<Instance>` (default `imp`) like `e2e.ps1`, generates small PDFs in a temp folder, runs the script as a child process and
checks the manifest, the collections and the book count through the API. Failures that the real service cannot be made to show
(500 on one book, a refusal for too many pages, counting upload calls) run against a small in-process stand-in server
(`Start-FakeApi`). The stack and its data directory are removed at the end (`-Keep` leaves them). The script refuses ports 8080
and 8081. Never point the import script or the tests at the real stack.

```powershell
cd personal-library-application
.\scripts\import-folder.tests.ps1 -Instance imp
```
