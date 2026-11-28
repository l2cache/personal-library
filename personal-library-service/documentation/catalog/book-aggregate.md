# Book, Author and Tag aggregates

The catalog's persistent model and its read side. Module `catalog`; conventions shared by every aggregate are in
[../architecture/aggregates.md](../architecture/aggregates.md).

## Code locations

- `catalog/Book` (aggregate root, table `book`), `Identification` (embedded value object), `BookAuthor`, `BookTag`
  (child rows), `IndexingMode`, `IndexingStatus`, `FieldSource`.
- `catalog/Author` (table `author`), `catalog/Tag` (table `tag`), created through `AuthorDirectory` and `TagDirectory`;
  repositories in `catalog/internal`.
- `catalog/BookService` - reads (`cards`, `view`, `get`, `cover`) and metadata correction (`update`, `BookPatch`).
- Migrations `V3__book.sql`, `V4__book_version.sql`, `V040_1__catalog_ready.sql` (identification, authors, tags,
  `book_image`, the `book_card` view, the Modulith event publication table).
- `catalog/web/BookController`, `BookDetail` (full book), `BookCardResponse` (grid line).

## Model

- **Book** holds the PDF reference (`pdfBlobId`), `originalFilename`, `pageCount`, `indexingStatus`, the embedded
  `Identification`, the author list (`BookAuthor.authorId`, ordered by the `ordinal` column), user and model tags
  (`BookTag`), the indexing plan (`indexingMode`, `tocPages` stored as text such as `5-8,12`, parsed by `PageRange`)
  and `catalogReadyAt`.
- **Identification** is title, subtitle, edition, publisher, publication year, ISBN, language and description. Every
  field has a provenance column (`title_source`, ...) of `FieldSource`: `USER`, `MODEL`, `PDF_METADATA`, or `FILENAME`
  (last resort for the title only). A field without a value has no source. The author list has one provenance
  (`authors_source`). The API exposes them as the map `sources` of `BookDetail` (keys `TITLE`, `SUBTITLE`, `AUTHORS`,
  `EDITION`, `PUBLISHER`, `YEAR`, `ISBN`, `LANGUAGE`, `DESCRIPTION`).
- **Author** is identified by `normalized_name` (accents and case removed, spaces collapsed); `sort_key` is
  "Surname, Given". Two books by the same author share one row.
- **Tag** is a flat label identified by its lower-cased name. `BookTag` carries `source` (`USER` or `MODEL`),
  `confidence` and `rejectedByUser`, so owner tags and model tags coexist. Only user tags are written at this point.
- **Cover images** are not part of the aggregate: table `book_image(book_id, kind COVER|THUMBNAIL, content_type,
  width, height, data bytea)`, written at upload. They are durable data in PostgreSQL; the cache directory is not
  involved.
- **`book_card`** is a database view over `book`, `author` and `book_image` for the grid: it lists only books with
  `catalog_ready_at` set and carries title, authors, file name, page count, status and whether a cover exists.
  `BookService.cards()` reads it with `JdbcClient`.

## Rules

- A book is visible in the catalog only when `catalogReadyAt` is set. `UploadService` sets it in the same transaction
  that inserts the book, so an unfinished book is never listed. Anything that lists books MUST read `book_card` (or
  apply the same condition).
- A field with provenance `USER` MUST NOT be overwritten by processing; only `BookService.update` changes it, and
  everything it changes becomes `USER`. `IdentificationMerge` implements the precedence for new books.
- Authors and tags MUST be created through `AuthorDirectory` / `TagDirectory` (one atomic upsert on the normalised
  name). Reason: concurrent uploads of books by the same author must not race on the unique name.
- Another module refers to a book, author or tag by id only.

## PATCH /api/books/{id}

Body `BookPatch`; a missing or null component means unchanged, an empty string clears an optional field (the title
cannot be empty: `400 BOOK_INVALID_METADATA`), a year of 0 or less clears the year, an empty author list clears the
authors, and `tags` replaces the owner's tags only (model tags stay). The answer is the new `BookDetail`.

## Pitfalls

- Child collections (`authors`, `tags`) are rewritten on every save of the aggregate.
- The `Identification` record has 16 components; to change one field use `toMap()` / `Identification.of(...)` instead
  of the constructor.
- `Book` has no `title` accessor: use `book.identification().title()`.
