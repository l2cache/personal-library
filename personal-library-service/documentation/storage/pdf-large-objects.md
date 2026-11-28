# PDF large objects

How PDFs are stored in and served from PostgreSQL. Module `storage`.

## Code locations

- `storage/PdfBlobStore` - the only code that touches large objects; `BlobInfo`, `BlobTooLargeException`,
  `DuplicateBlobException`.
- `db/migration/V2__pdf_blob.sql` - table `pdf_blob` and the `lo_manage` trigger.
- `catalog/UploadService` (writer) and `catalog/web/BookController#file` (reader) are its callers.

## Model

`pdf_blob(id, oid, size_bytes, sha256 unique)` holds one row per stored PDF; `oid` points at a PostgreSQL large object.
The trigger `pdf_blob_lo_manage` (`lo_manage(oid)`) unlinks the large object when its row is deleted or its `oid`
changes, so rows and objects cannot drift apart. A `book` references its blob by `pdf_blob_id`.

## Rules

- Content MUST be moved only through fixed-size buffers (128 KiB) between the source stream, the SHA-256 digest and
  the large object, and between the large object and the output stream. Reason: the library holds PDFs of up to
  200 MiB and the service runs with a small heap; the `largeFileTest` task proves it with a 256 MB heap.
- `PdfBlobStore.store` MUST run inside the caller transaction (it is `Propagation.MANDATORY`). Reason: the
  large-object API needs a non-autocommit connection, and rolling the transaction back is what removes the object of
  a rejected upload. Large-object creation is transactional, so no cleanup code exists.
- `store` counts bytes while copying and throws `BlobTooLargeException` as soon as the count exceeds `maxBytes`; a
  stream of exactly `maxBytes` bytes is accepted (inclusive limit).
- `store` throws `DuplicateBlobException(existingId)` when a blob with the same SHA-256 exists; the rollback of the
  caller removes the new object.
- Reads (`PdfBlobStore.read`) seek inside the large object (`seek64`), so a byte range costs only the bytes requested.
  They run in their own read-only transaction unless the caller already has one. A reader holds one database
  connection for as long as it streams.

## Pitfalls

- The PostgreSQL JDBC driver is an `implementation` dependency (not only runtime) because `storage` uses
  `org.postgresql.largeobject`.
- Backups of the data directory include the PDFs (they live in `pg_largeobject`).
