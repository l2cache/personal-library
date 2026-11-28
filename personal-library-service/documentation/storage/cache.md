# Local cache

Disposable local files derived from PostgreSQL. Module `storage`.

## Code locations

- `storage/CacheDirectory` - materialises PDFs, evicts, discards.
- `storage/PdfLocalCopy` - handle on one materialised file.
- `storage/CacheProperties` - configuration.

## Model

`CacheDirectory.openPdf(blobId)` returns a `PdfLocalCopy` whose `path()` is `<cache>/pdf/<blobId>.pdf`, copied from the
large object (to a `.part` file, then an atomic move) when absent. It exists because PDFBox needs a random-access
file. The copy is pinned while the handle is open and unpinned by `close()` (use try-with-resources).

After every `openPdf` the directory is trimmed: files beyond `personal-library.cache.max-bytes` are deleted, least
recently used first (`lastModified`, refreshed on every open); pinned files and the file just opened are kept.
`discardPdf(blobId)` removes a copy that is not pinned (used when an upload is rejected).

## Rules

- Nothing in the cache directory is durable. Code MUST be able to rebuild any file from PostgreSQL and MUST NOT
  assume a file exists between two calls. Reason: the owner may delete the directory at any time, and containers are
  recreated with an empty cache volume.
- The directory MUST be created on demand (`openPdf` does), not only at startup.
- Download and Range requests MUST NOT use the cache; they stream from the large object (see
  [pdf-large-objects.md](pdf-large-objects.md)). Reason: download URLs must work with an empty cache without a
  materialisation delay.
- Opening is locked per blob: concurrent callers of one blob wait for a single materialisation, other blobs are not
  blocked. The pin map has its own short critical section; a file is pinned before its existence is checked, so
  eviction cannot remove it in between.
- Half-written `<id>-*.part` files left by a crash are deleted when `CacheDirectory` is created; they never count
  against the budget (only `.pdf` files do).

## Configuration

| Property / variable | Default | Meaning |
|---|---|---|
| `personal-library.cache.directory` / `PL_CACHE_DIR` | `${java.io.tmpdir}/personal-library-cache`; the Docker image sets `/var/cache/personal-library` (the `pl-cache` volume) | Cache root |
| `personal-library.cache.max-bytes` / `PL_CACHE_MAX_BYTES` | 10 GiB | Size budget for materialised PDFs |

Integration tests point the directory at a temporary directory (`AbstractIntegrationTest.CACHE_DIR`).
