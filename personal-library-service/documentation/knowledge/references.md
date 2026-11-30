# References: works a book names and the books of the library they are

The works the author of a book refers to, found by `EXTRACT_KNOWLEDGE`, stored once per book and resolved to a book of the
library by `LINK_KNOWLEDGE`. The concept side of the same stages is in [concept-graph.md](concept-graph.md).

## Code locations

- `knowledge/internal/ReferenceResolver` (candidates and the decision), `LinkKnowledgeStage` (writes the references and
  asks again about the other books' unresolved ones), `KnowledgeRules` (`REFERENCE_CANDIDATES`, `REFERENCE_GROUP`,
  `TITLE_FLOOR`, `MAX_BOOK_REFERENCES`, `MENTIONS_PER_REFERENCE`).
- `knowledge/WorkReferences` (public read port: `of(bookId)`, `citedBy(bookId)`), `knowledge/web/KnowledgeController`.
- Decision `prompts/knowledge/resolve-reference`; tables `work_reference`, `work_reference_mention`.
- Tests: `ReferenceResolutionIT`, `ReferencesTab.test.tsx`, Playwright `references.spec.ts`.

## What is stored

Extraction gives per part the referenced works: title, authors, year (or none), the label of the passage and the quoted
words that name the work. `LINK_KNOWLEDGE` stores each work once per book (`work_reference`, folded title and authors; at most
`MAX_BOOK_REFERENCES` = 300) with every place where the author names it (`work_reference_mention`, at most
`MENTIONS_PER_REFERENCE` = 20). A mention is *exact* when the quoted words were found in the chunk text: the reader opens at
those words (`/books/{id}/read?page=P&hl=S-E&gen=G`); otherwise it opens at the page (shown as "passage" in the UI).

## Resolution to a book of the library

1. **Candidates, no model** (`ReferenceResolver`): books of the library other than the citing one whose title is
   trigram-similar to the reference title (at least `TITLE_FLOOR` = 0.3) or contains it or is contained in it; the best
   `REFERENCE_CANDIDATES` = 5 by title and authors.
2. Without a candidate the work is not in the library (`NONE`, no question).
3. With candidates the decision `knowledge/resolve-reference` chooses one of them or `NONE`, in groups of `REFERENCE_GROUP`
   = 15 references. A choice at or above the threshold is `RESOLVED` with the confidence; `NONE` is `NONE`; a choice below the
   threshold leaves the reference `UNDECIDED` (the UI says "Not sure it is in your library"). A refusal or an invalid answer
   is not an answer: the reference keeps what it had, nothing is remembered and the stage ends degraded, so the engine asks
   again. When the book a reference was resolved to is deleted, the reference becomes `UNDECIDED` with no remembered
   candidates (a trigger on `work_reference`) and is asked about again when a book that could be the work arrives.
4. What was asked is kept as `candidates_hash` (the reference, its candidates and the decision file's version): a reference
   is asked again only when a book that could be the work has arrived or gone. A book that finishes linking therefore makes
   the stage ask about the unresolved references of the other books that could name it ("N references of other books now
   resolved"), so the order in which books are added does not matter.

The decision runs online in both indexing modes.

## API

- `GET /api/books/{id}/references`: `{references: [{id, title, authors, year, resolution, resolvedBook, confidence,
  mentions: [{pdfPage, quote, exact, sectionTitle, headingPath, readerPath}]}]}`.
- `GET /api/books/{id}/cited-by`: the books of the library that refer to this one: `{citedBy: [{citingBook, title, authors,
  year, mentions}]}`.

## UI

The "References" section of the book page has the tabs "Works referenced" and "Cited by"
([../../../personal-library-ui/documentation/features/book-page.md](../../../personal-library-ui/documentation/features/book-page.md)).
