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
- **Library**: every book that is ready in the active space. None ready: problem `LIBRARY_EMPTY`.
- **Collection**: evaluated now (manual members or the smart predicate over the current library). A collection in state
  `NEEDS_ATTENTION` or `UNREADABLE` is not used: problems `COLLECTION_NEEDS_ATTENTION` / `COLLECTION_UNREADABLE`; unknown
  id `COLLECTION_NOT_FOUND`; no member ready `COLLECTION_EMPTY`.
- **Selected books / one book**: each book is checked for existence and readiness; a book that cannot be consulted is
  listed in `excluded` with a reason (`NOT_IN_LIBRARY`, `INDEXING_IN_PROGRESS`, `INDEXING_FAILED`, `NO_TEXT_LAYER`,
  `NOT_EMBEDDED_IN_SPACE`, `NOTHING_TO_INDEX`, `PASSAGES_OUTDATED`). If none is left the scope is unusable.
- **Section**: bound to the book's current text generation. If the section id no longer exists (the tree was rebuilt,
  ids are regenerated) it is found again by heading path and occurrence (`reboundBy: HEADING_PATH`); otherwise
  `SECTION_NOT_FOUND`. A section not placed in the text (no char range) cannot be searched.
- The consulted books become a `PassageScope` (`Books` or `Span`) via `ScopeResolution.passageScope()`; `null` when
  unusable.

## HTTP

`POST /api/scopes/resolve` with a `ScopeDocument` returns the resolution (HTTP 200 also for an unusable scope: the
problem is part of the answer; malformed input is 400).
