# Discovery: connections (chapters of a concept)

`GET /api/concepts/{id}/chapters` answers where the books speak of the same concept. It reads the knowledge graph only (no
model call, no stored run). Query rules shared with the other discovery queries are in
[starting-points.md](starting-points.md). Code: `discovery/internal/ConceptChaptersReader`, records `DiscoveryRun.ConceptChapters`,
`ChaptersOfBook`, `ChapterMention`; test `ConceptChaptersIT`.

## Result

- The concept (name, description, aliases) and, for each **ready** book that speaks of it (most mentions first), its sections
  in reading order: one entry per section with the number of mentions, the kinds of mention (`DEFINES` first), what the
  author says at the strongest mention (`DEFINES`, `EXPLAINS`, `APPLIES`, `CRITIQUES`, `MENTIONS`, then the earliest) and a
  `readerPath` that opens the reader at that mention (the highlight only when the mention is of the book's current text).
  A mention without a section is grouped by its page. At most 50 sections per book (`SECTIONS_LIMITED`); only the ready books are read, and of each at most 500 mentions in reading
  order (the number of all its mentions is still reported, and the note then says "or more" sections), grouped and limited in SQL.
- Books that speak of the concept but are not ready for discovery are not used; they are listed in `notReady` with the
  reason (`BOOKS_NOT_READY`). A book read only in part says so (`BOOK_PARTLY_READ`).
- Notes for a sparse graph: `ONE_BOOK_ONLY` (only one ready book speaks of it, so there is nothing to trace across books;
  its sections are listed all the same) and `NO_READY_BOOK_SPEAKS_OF_IT`.
- `404 CONCEPT_NOT_FOUND`.

## Finding a concept

`GET /api/concepts?shared=true&q=` (see [../knowledge/concept-graph.md](../knowledge/concept-graph.md)) lists concepts, those of
most books first; `shared=true` keeps the concepts of at least two books, the connections between books.
`GET /api/discovery/overview` gives `concepts` and `sharedConcepts` of the ready books, so a screen can say that there is
nothing shared before a concept is chosen.
