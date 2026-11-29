# Source scopes

A **scope** says which books (or which part of one book) a question may consult. It is a first-class, validated value
stored as versioned JSON, resolved explicitly at question time. Module `retrieval`.

## Code locations

- `retrieval/SourceScope` (sealed: `Library`, `OfCollection`, `SelectedBooks`, `OneBook`, `OfSection`), `ScopeKind`,
  `ScopeDocument` (the JSON form), `SectionLocator`, `StoredScope` (reads stored JSON, never throws).
- `retrieval/ScopeResolver` (port) and `retrieval/internal/DefaultScopeResolver`; result `ScopeResolution`.
- Tests: `ScopeResolverIT` (every kind and every exclusion reason), `ScopeAndSettingsValueTest`.

## Model

`ScopeDocument` is flat: `{version, kind, bookId, bookIds, collectionId, sectionId, locator}`; `kind` says which fields
count. Version is 1; unknown properties are ignored; an unreadable stored document becomes a resolution with problem
`SCOPE_UNREADABLE` rather than an exception. Invalid input (no book for kind BOOK, more than 200 books, empty locator
path) is `SCOPE_INVALID` (400).

Section scopes carry a `locator` (heading path, occurrence among equal paths, text generation) next to the section id.

## Resolution rules (`ScopeResolver.resolve`)

- The result is `ScopeResolution`: `usable`, `problem` (code and message), `books` consulted, `excluded` books with a
  reason, counts, the `section` span, `collection` info and the embedding `spaceKey`. Nothing is dropped silently.
- **Library**: every book that is ready in the active space; the search runs over a predicate on the ready books, not
  over a list of ids. None ready: problem `NO_READY_BOOKS`.
- **Collection**: evaluated now (manual members or the smart predicate over the current library). A collection in state
  `NEEDS_ATTENTION` or `UNREADABLE` is not used: problems `COLLECTION_NEEDS_ATTENTION` / `COLLECTION_UNREADABLE`; unknown
  id `COLLECTION_NOT_FOUND`; no member ready `NO_READY_BOOKS` (the excluded books say why). The search runs over the
  collection's own membership predicate (`CollectionMembership.predicate`), never over a list of ids.
- **Selected books / one book**: each book is checked for existence and readiness; a book that cannot be consulted is
  listed in `excluded` with a reason (`NOT_IN_LIBRARY`, `INDEXING_IN_PROGRESS`, `INDEXING_FAILED`, `NO_TEXT_LAYER`,
  `NOT_EMBEDDED_IN_SPACE`, `NOTHING_TO_INDEX`, `PASSAGES_OUTDATED`). If none is left the scope is unusable
  (`NO_READY_BOOKS`). The selected ids reach the database as one array parameter (`= ANY (SELECT unnest(...))`), so
  the number of books never changes the number of bind parameters; a scope of thousands of books is as valid as one
  of ten. `books` and `excluded` list at most 200 each (`bookCount`, `excludedCount` carry the totals).
- **Section**: bound to the book's current text generation. If the section id no longer exists (the tree was rebuilt,
  ids are regenerated) it is found again by heading path and occurrence (`reboundBy: HEADING_PATH`); otherwise
  `SECTION_NOT_FOUND`. A section not placed in the text (no char range) cannot be searched
  (`SECTION_NOT_PLACED`); a section whose range is empty (`charEnd <= charStart`, for example "Copyright and Credits"
  before the next heading) holds no text of its own and is `SECTION_EMPTY`: "this section holds no text of its own".
  A parent whose own opening is empty but whose subsections hold text has a range that covers them and stays usable.
  The picker disables empty sections with the same reason.
- The consulted books become a `PassageScope` (`Books` or `Span`) via `ScopeResolution.passageScope()`; `null` when
  unusable.

## Storing a scope

A composer (questions, comparisons) must store the scope **returned** by `resolve` (`scope`, which for a section
carries the `locator`: heading path, occurrence, text generation), not the raw value of the picker: the locator is what
finds the section again after the tree was rebuilt and its ids regenerated. `ScopeResolver.anchor` does the same for a
section scope and is what a server-side composer calls before storing.

## HTTP

`POST /api/scopes/resolve` with a `ScopeDocument` returns the resolution (HTTP 200 also for an unusable scope: the
problem is part of the answer; malformed input is 400).
