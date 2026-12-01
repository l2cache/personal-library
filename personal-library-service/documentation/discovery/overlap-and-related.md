# Discovery: overlap of two books and related books

Two reads of what the knowledge stages stored. Neither makes a model call or stores a run. Notes use the shape of
[starting-points.md](starting-points.md). Code: `discovery/internal/OverlapViewer`, `RelatedBooksFinder`; `knowledge/BookOverlaps.pair`;
records `DiscoveryRun.BookPairOverlap`, `OverlapSection`, `OverlapSample`, `OverlapPassage`, `OverlapTopic`, `RelatedBooks`,
`RelatedBook`, `RelatedReason`. Tests: `OverlapViewIT`, `RelatedBooksIT`. The OVERLAP stage that writes the data is in
[../knowledge/overlap.md](../knowledge/overlap.md).

## `GET /api/discovery/overlap?bookA=&bookB=`

- The two books, `ready` (for discovery on their current text) for each. `compared` is false when either is not ready: the pair
  has not been worked out, `score` is null and the note `BOOKS_NOT_READY` names the book(s); nothing is said about the overlap.
- Compared: `score` (the larger of the two shares), `sharedA` / `sharedB` (the share of each book's text in the overlapping
  sections), `topics` (the sections grouped by topic label, with the best level) and `sections`. Books that were compared and
  share nothing give `score: 0`, no sections and the note `NO_OVERLAP`. A book read only in part: `BOOK_PARTLY_READ`.
- Each section pair: the section of A and of B (heading path, PDF page, `readerPath`), `level` (`overlapping`, `near-duplicate`),
  the score and mean similarity, the topic (and `topicConceptId`) and **samples**: the chunk pair(s) that brought the sections
  together, one passage from each side with its heading, PDF and printed page and `readerPath` (highlighted when the book's text
  is the one the overlap was computed on). `text` follows the book's excerpt policy (`FULL`, `SHORT` cut at 400 characters,
  `NONE` gives null); the link is always given. Samples whose chunks are gone (the text was cut again) or whose book is not
  ready for questions are left out with the note `SAMPLES_UNAVAILABLE`.
- `A` is the first book asked about in every field, whichever way the pair is stored. `400 DISCOVERY_INPUT_INVALID` (a book
  missing or both the same), `404 BOOK_NOT_FOUND`.

## `GET /api/books/{id}/related?limit=`

Books related to the book, each with `reasons` (`kind` and a sentence), most related first; `score` only orders the list (sum of
weights: overlap 2 x score, shared concepts up to 1 for 5 or more, a reference 1 each way, the same author 0.6, the same
category 0.4). `limit` 1 to 50, default 20 (`RELATED_LIMITED`).

| kind | needs | meaning |
|---|---|---|
| `OVERLAP` | both ready | shares of each book in the overlapping sections |
| `SHARED_CONCEPTS` | both ready | number of concepts both speak of and up to three names |
| `REFERS_TO`, `REFERRED_BY` | this book ready | a resolved reference of this book to it, or of it to this book |
| `SAME_AUTHOR` | catalog | at least one author in common (`book_card.author_ids`) |
| `SAME_CATEGORY` | catalog | at least one category in common (`book_card.category_ids`), named |

`discoveryReady` says whether the book is ready. When it is not, only the last two kinds are produced and the note
`BOOK_NOT_READY` says so. Related books that are not ready themselves are listed (`ready: false`) with their catalog reasons.
No relation at all: `NOTHING_RELATED`. `404 BOOK_NOT_FOUND`, `400 DISCOVERY_INPUT_INVALID` (limit). The overlaps seen from one
book (`GET /api/books/{id}/overlaps`) are in the knowledge documents.
