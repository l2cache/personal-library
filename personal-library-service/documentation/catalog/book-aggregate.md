# Book and Author aggregates

The catalog's persistent model and its read side. Module `catalog`; conventions shared by every aggregate are in
[../architecture/aggregates.md](../architecture/aggregates.md).

## Code locations

- `catalog/Book` (aggregate root, table `book`), `Identification` (embedded value object), `IdentificationStatus`
  (embedded, the outcome of identification), `BookAuthor`, `IndexingMode`, `IndexingStatus`,
  `FieldSource`, `IdentificationState`.
- `catalog/Author` (table `author`), created through `AuthorDirectory`; repositories in `catalog/internal`. Tags are not
  part of the book: they belong to `organization` ([../organization/tags-categories.md](../organization/tags-categories.md)).
- `catalog/AuthorUnits` - who counts as "the same author" when books are set side by side (the author unit of a book:
  the set of its catalog authors); used by the comparison of authors ([../conversation/comparison.md](../conversation/comparison.md)).
- `catalog/BookService` - reads (`view`, `get`, `cover`, `requireExists`) and metadata correction (`update`, `BookPatch`).
- `catalog/BookCardProjector` - maintains the `book_card` table; `CatalogSearch` reads it
  ([catalog-search.md](catalog-search.md)).
- Migrations `V3__book.sql`, `V4__book_version.sql`, `V040_1__catalog_ready.sql` (identification, authors, the tag
  tables, `book_image`, the `book_card` table, the Modulith event publication table), `V100_1__...` (search columns of
  `book_card`, organization tables).
- `catalog/web/BookController`, `BookDetail` (full book), `BookCardResponse` and `BookCardPageResponse` (grid).

## Model

- **Book** holds the PDF reference (`pdfBlobId`), `originalFilename`, `pageCount`, `indexingStatus`, the embedded
  `Identification` and `IdentificationStatus`, the author list (`BookAuthor`, ordered by the `ordinal` column, with a
  `role`, always `AUTHOR`), the indexing plan (`indexingMode`, `tocPages` stored in
  `toc_page_ranges` as text such as `5-8,12`, parsed by `PageRange`) and `catalogReadyAt`.
- `indexingStatus` (`IndexingStatus`) is derived from the processing jobs and is read-only in the aggregate
  (`@ReadOnlyProperty`): saving a book never writes it. `IndexingProgress.setStatus` changes it with a plain statement
  (no version bump, so it cannot conflict with a metadata correction) and publishes `BookMetadataChanged`; see
  [../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md).
- **Identification** is title, subtitle, edition, publisher, publication year (column `published_year`), ISBN, language
  and description. Every field has a provenance column (`title_source`, ...) of `FieldSource`: `USER`, `MODEL`,
  `PDF_METADATA`, or `FILENAME` (last resort for the title only). A field without a value has no source. The author list
  has one provenance (`authors_source`), null when the book has no authors. The API exposes them as the map `sources` of
  `BookDetail` (keys `TITLE`, `SUBTITLE`, `AUTHORS`, `EDITION`, `PUBLISHER`, `YEAR`, `ISBN`, `LANGUAGE`, `DESCRIPTION`).
- **Readiness**: `identification_state` is `PENDING` (stored, being identified, not listed), `IDENTIFIED` (by the model),
  `SUPPLIED` (the owner gave title and authors) or `FALLBACK` (the model could not identify it; `identification_failure`
  and `identification_call_id` say why). The database enforces `catalog_ready_at IS NULL` exactly while the state is
  `PENDING` (`book_ready_iff_identified`), so a book is listed if and only if its identification finished.
- **Author** is identified by `normalized_name` (lower case; accents removed from Latin, Greek and Cyrillic letters only,
  combining marks of other scripts are kept; spaces and periods ignored, so "J.R.R. Tolkien" and "J. R. R. Tolkien" are
  one author); `display_name` is what is shown and `sort_name` is "Surname, Given". Two books by the same author share one
  row. The key is computed once, in `Author.normalize`, when an author is written (`AuthorDirectory`), and the unique
  index on `author.normalized_name` is what makes "the same author" a database fact; `book_author` and
  `book_card.author_ids` (gin-indexed) refer to authors by id, so no other module folds names itself. Name variants
  ("V. Subramaniam", "Venkat Subramaniam", "Tolkien, J.R.R.") are different authors until the owner corrects the name.
- **Cover images** are not part of the aggregate: table `book_image(id, book_id, kind COVER|THUMB, media_type, width,
  height, bytes)`, written at upload and never changed. They are durable data in PostgreSQL; the cache directory is not
  involved. The `id` is the strong ETag of the image.
- **`book_card`** is a denormalised table, one row per catalog-ready book, for the grid and the search: title,
  author display names, file name, page count, indexing status, identification state, whether a cover exists,
  `catalog_ready_at`, `created_at`, plus the search columns and the facets of other modules (columns and queries:
  [catalog-search.md](catalog-search.md)). `BookCardProjector` upserts the row on `BookMetadataChanged`, which is
  published in the transaction that changes the book.

## Rules

- A book is visible in the catalog only when `catalogReadyAt` is set; `book_card` has a row exactly then. Anything that
  lists books MUST read `book_card`.
- Whoever changes what the grid shows MUST publish `BookMetadataChanged` in the same transaction (a change of
  `indexing_status` included).
- A field with provenance `USER` MUST NOT be overwritten by processing; only `BookService.update` changes it, and
  everything it changes becomes `USER`. `IdentificationMerge` implements the precedence.
- The author list and its provenance move together: an empty list has no provenance (`Book.withAuthors`).
- Authors MUST be created through `AuthorDirectory` (one atomic upsert on the normalised name,
  issued in the order of the names). Reason: concurrent uploads of books by the same author must not race on the unique
  name, and two uploads that share authors in opposite order must take the row locks in the same order.
- Another module refers to a book or author by id only.

## PATCH /api/books/{id}

Body `BookPatch`; a missing or null component means unchanged, an empty string clears an optional field (the title
cannot be empty: `400 BOOK_INVALID_METADATA`), a year of 0 or less clears the year, an empty author list clears the
authors and their provenance. Tags are not part of the patch (`PUT /api/books/{id}/tags`, see
[../organization/tags-categories.md](../organization/tags-categories.md)). Values are validated
(`IdentificationRules`): title and subtitle up to 500 characters, edition and publisher 200, description 5,000, an author
name 200, at most 50 authors; the year between 1000 and next year; the ISBN a valid ISBN-10 or ISBN-13, stored
without hyphens; the language a code such as `en` or `pt-BR`. Anything else is `400 BOOK_INVALID_METADATA`.

**ETag and version.** The `ETag` of a book (`GET`, `POST`, `PATCH`, identification again, in the `book` of its answer) is `"<version>-<digest>"`: the
optimistic-locking `version` (also in the body) and 12 hex characters of the SHA-256 of the whole representation. The
digest changes with anything in the answer, including values processing changes without a new version (the indexing
status, the cover), so a conditional `GET` never gets a stale 304 and `GET` needs no `no-store`. Only the part before the
dash is a concurrency token: `If-Match` compares the version, never the digest, so a status change between `GET` and
`PATCH` is not a conflict. A bare version (`"3"`) is accepted too.

The request may carry `If-Match` with the `ETag` of the book as `GET` returned it: a book whose version has changed
since is `412 BOOK_VERSION_CONFLICT`, one that changes while the correction is applied is `409 BOOK_CONFLICT`; a malformed
header is `400 IF_MATCH_INVALID`. Without the header there is no check. The answer is the new `BookDetail`.

## Pitfalls

- The child collection `authors` is rewritten on every save of the aggregate.
- The `Identification` record has 16 components; to change one field use `toMap()` / `Identification.of(...)` instead
  of the constructor.
- `Book` has no `title` accessor: use `book.identification().title()`.
- A book saved twice by one upload (stored, then identified) has version 1 when the response is built.
