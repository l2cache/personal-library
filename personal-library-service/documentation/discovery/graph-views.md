# Discovery: graph views (the library, a book's dependencies and concepts, a concept's neighbourhood)

Four read-only endpoints that shape the knowledge graph for drawing. They read what `EXTRACT_KNOWLEDGE`, `LINK_KNOWLEDGE`,
`OVERLAP` and the reference resolution stored ([../knowledge/concept-graph.md](../knowledge/concept-graph.md),
[../knowledge/overlap.md](../knowledge/overlap.md), [../knowledge/references.md](../knowledge/references.md)), make no model call
and store nothing durable: every answer is computed from the tables at the moment of the request (the two book-against-book
aggregates are kept in memory while the ready books stay the same, see Cost). Code: `discovery/GraphViews` (all
result records), `discovery/internal/LibraryMapReader`, `BookPairs` (the cached aggregates), `DependenciesReader`, `BookConceptGraphReader`,
`ConceptNeighbourhoodReader`, `BuildsOn` (the one definition of "builds on"); controller `discovery/web/DiscoveryController`.
Tests: `GraphViewsIT`, `GraphViewsTimingIT` (on demand).

## Rules every view shares

- **Only books ready for discovery are drawn** (`KnowledgeGraph.readyBooks()`, see [starting-points.md](starting-points.md)).
  A book read only in part carries `partial`, `gaps`, `skipped` and `parts` on its node and the result has a note
  (`BOOKS_PARTLY_READ`, `BOOK_PARTLY_READ`). Books that are not ready are counted in `coverage` (the map) or named in a note,
  and no edge touches them. A book that is not ready gets `ready: false`, no graph and the note `BOOK_NOT_READY`.
- **Every cut is reported** in `notes` with a stable code and, for the map, in `cut`.
- **Reader links**: a place (`GraphPlace`) is the strongest mention of a concept in a book (`DEFINES`, `EXPLAINS`, `APPLIES`,
  `CRITIQUES`, `MENTIONS`, then the earliest) with a `readerPath` that highlights it while the book's text is the one the
  mention was found in.
- `400 DISCOVERY_INPUT_INVALID` for a bad parameter; `404 BOOK_NOT_FOUND`, `CONCEPT_NOT_FOUND`, `COLLECTION_NOT_FOUND`,
  `CATEGORY_NOT_FOUND`.

## Library map: `GET /api/graph/books?collectionId=&categoryId=&kinds=&perBook=`

Nodes are the ready books, restricted to a collection (`CollectionMembership.predicate`, manual or smart) and/or a category
(its subcategories included, as the catalog filter does). A node has its title, authors, assigned categories, manual
collections (a smart collection holds no stored membership), distinct concept count, reading status and the partial flags.
`coverage` is the catalog coverage of every discovery query; `inScope` counts the nodes.

Edges: an edge is identified by `(source, target, kind)` (two books can have one of each kind, and a `CITES` or `BUILDS_ON`
edge each way). `strength` is 0 to 1 and comparable within a kind only; `evidence` holds the one number the strength does not
give (the map is kept small, the dependencies view has the rest); field names are in `GraphViews.GraphEdge`:

| kind | direction | strength | built from |
|---|---|---|---|
| `OVERLAP` | none (`source` has the smaller id) | `book_overlap.score` | the OVERLAP stage |
| `SHARED_CONCEPTS` | none | Jaccard index of the two books' concepts that tell books apart (see below); at least 3 shared | `concept_mention` |
| `CITES` | source cites target | 1 | resolved `work_reference` rows |
| `BUILDS_ON` | source builds on target | prerequisites / 10, saturating at 1 (ten and a hundred draw alike; `evidence.prerequisites` has the number); at least 2 prerequisites | see below |

`kinds` (comma separated, case-insensitive) selects which kinds are computed. **Cut**: for each undirected kind the strongest
edges first, an edge kept only while both its books have fewer than `perBook` (default 8, 1 to 50) edges of that kind, so a
book never has more than `perBook` edges of a kind; every kind sends at most 1,000 edges, strongest first (a whole map
stays under 1.5 MB, asserted by the timing test at 230 and 2,000 books). `cut.kinds` lists candidates and kept edges per kind
and the note `EDGES_LIMITED` says how many were dropped; `cut.hubBooks` is the hub threshold below.

**Concepts that tell books apart.** A concept counts for `SHARED_CONCEPTS` and `BUILDS_ON` when at least two and at most
`hubBooks` ready books speak of it (for `BUILDS_ON`, as many books teach it or work with it). One book alone says nothing
about two books; a concept of a large share of the library says nothing about which two are alike. `hubBooks` is 25% of the
ready books, at least 20 and at most 120 (the ceiling is a cost guard: a concept of more books costs a pair for every two
of them), so a small library keeps its central concepts and a large one does not drown in them. The Jaccard index counts the
same concepts in numerator and denominator: the concepts that tell books apart that each of the two books speaks of (their
number is in neither the node's `concepts`, which counts every concept of the book, nor the evidence).

## BUILDS_ON

Book B builds on book A when there is a concept X such that

1. a ready book states `X PREREQUISITE_OF Y` for a concept Y, where the relation reads "`from` must be understood before
   `to`" exactly as stored (`concept_relation.from_concept_id` is X, `to_concept_id` is Y; the extraction prompt defines it
   so, and `PrerequisitesFinder` follows `from` up from `to`);
2. B works with Y: it has a mention of Y of a kind other than `MENTIONS` (a name that is merely dropped does not make a
   book need anything);
3. A teaches X: it has a `DEFINES` or `EXPLAINS` mention of X;
4. B does not teach X itself (no `DEFINES` or `EXPLAINS` mention of X in B), and A is not B.

The weight is the number of distinct X. The relation may be stated by any ready book, not only by A or B: it is a fact of the
library's graph. The edge points from the book that needs to the book that teaches (`source` builds on `target`); to draw a
reading order the foundation comes first. `PART_OF`, `ALTERNATIVE_TO` and `CONTRASTS_WITH` do not count.

## Dependencies: `GET /api/books/{id}/dependencies?depth=`

Layered for a drawing: layer 0 is the book, -1 the books it builds on, 1 the books that build on it; `depth` 2 (default 1)
adds layer -2 and 2 (a book found in several layers is in the nearest). Each book expands to its 12 strongest neighbours in
each direction (counted against every builder and foundation that exists up to the bound of 50 per direction: the note says
so when more than 12 exist) and the drawing holds at most 60 books (note `DEPENDENCIES_LIMITED`). Here a single prerequisite is enough to
make an edge (the map's floor of 2 serves a library-wide picture); edges are sorted by weight.

A `BUILDS_ON` edge has `weight` (distinct prerequisites) and up to 5 `evidence` items, the prerequisites more books state
first: the prerequisite concept X, the concept Y of the source it is needed for, how many ready books state it, `taughtIn`
(where the target teaches X) and `neededIn` (where the source works with Y), both with reader links. A `CITES` edge (a
resolved reference of the source to the target, among the books drawn, in either direction) lists the cited works with the
reader link to where the source names the work. Note `NO_DEPENDENCIES` when nothing links the book to another.

## Concept map of a book: `GET /api/books/{id}/concept-graph?limit=`

Nodes: the book's concepts with most mentions (default 60, at most 200), each with mentions, mentions by kind, the strongest
kind, the number of other ready books that speak of it and a place. Edges: the relations the book itself states between those
concepts, typed as stored (`PREREQUISITE_OF` from before to, `PART_OF` from part to whole, the other two symmetric), each with
`statedByOthers`, the number of other ready books that state the same relation. `concepts` and `relations` are the book's
totals; `CONCEPTS_LIMITED` says what lies outside.

## Neighbourhood of a concept: `GET /api/concepts/{id}/neighbourhood?types=&limit=`

The relations of the concept in the ready books, one per (other concept, type, direction) with `books`, the number of ready
books that state it, and up to 5 of them (`statedBy`); `outgoing` says whether the concept is `source`. Most-stated first,
capped at `limit` (default 40, at most 200; `relationsTotal`, note `RELATIONS_LIMITED`). `neighbours` are the other concepts
with the number of ready books and mentions that speak of them, so a screen can expand node by node. `books` lists the ready
books that speak of the concept, most mentions first, at most 30 (`booksTotal`), each with its strongest mention;
`booksNotReady` counts the others.

## Cost

Nothing is stored. The two book-against-book aggregates, `SHARED_CONCEPTS` (a self join of the (book, concept) pairs) and
`BUILDS_ON` (the prerequisite relations joined with who works with and who teaches each concept), cost seconds on a library
of the owner's size, so `BookPairs` keeps them in memory together with the overlaps and the citations (cheap, but a map read
asks for them again and again):

- **Key.** The version of the set of ready books, computed by `DiscoveryLibrary.snapshot()` from the very rows it returns
  (each ready book, when it became ready, on which text generation: the same rows and join as `KnowledgeGraph.readyBooks()`),
  so a read keys and builds the aggregates from the set it draws. The aggregates are also too old after 15 minutes.
- **Warm-up.** `AggregatesWarmup` starts the computation on the `graph-aggregates` thread when the application is ready, so
  the first read after a restart finds them. Only a read that comes before it has finished computes on the request.
- **Stale while revalidating.** When the version changed (a book became ready, stopped being ready or was deleted) a read is
  answered with the earlier aggregates and the note `AGGREGATES_STALE`, and the `graph-aggregates` thread computes the new
  ones; reads while it runs do not start another. A failed recomputation (an `Error` too) is logged with its cause, the earlier
  aggregates stay and **no new attempt starts for 30 to 60 seconds** (a random back-off per process), so a database that is down
  is not asked again on every read. The first computation (no aggregates yet) follows the same rule: a read during the back-off
  fails at once with the earlier error as its cause. The readers drop the pairs of books that are not in their own snapshot. During an import
  almost every read is therefore answered at once, with edges that may lag the newest books by one computation (seconds at the
  owner's size, 9 s at 2,000 books). `personal-library.discovery.graph-aggregates-background=false` computes on the request
  instead (the tests).
- **Bounded.** Each book keeps its 50 strongest pairs of each undirected kind (a pair stays while it is among the strongest
  of either of its books), so memory grows with the number of books, not with the number of pairs; the library map allows at
  most 50 edges per book and kind for this reason. A `BUILDS_ON` pair is kept while it is among the 50 strongest of its
  builder or among the 50 strongest of its foundation (two separate bounds), so the builders of a book are never crowded
  out by the books it builds on; the dependencies view takes at most 12 per direction, so what it lists is exact. `cut.kinds`
  counts the candidates the aggregates hold, which for `BUILDS_ON` can be fewer than exist when a book is in more than 50
  pairs in one direction.
- **A collection or a category is computed on its own.** The cached pairs hold each book's strongest pairs over the whole
  library, which may all lie outside a small scope, so a scoped map would miss edges that exist. A scoped read computes the
  pairs among the books of the scope (`BookPairs.scoped`, one statement for the shared concepts and one for `BUILDS_ON`,
  restricted to the scope; the overlaps and citations are read from the tables) with the same rules: whether a concept tells
  books apart is still decided over all ready books (the hub rule), so a book has the same pair with the same strength in the
  whole library and in a scope; the bound of 50 per book is taken among the books of the scope, so every edge a scoped map can
  show (at most `perBook` of 50 per book) is there. The result is kept for the same set of ready books and scope (16 scopes,
  15 minutes) and is never stale. Dependencies list the prerequisites behind at most 24 edges (the book's own first), note
  `EVIDENCE_LIMITED`; each costs one lookup, and uses the same hub rule as the pairs.

`GraphViewsTimingIT` (`timingTest`, on demand) seeds the size of the owner's library (230 books, 28,700 concepts, 103,000
mentions, 25,000 relations; concepts clustered in topics, a few spoken of by many books) and one nine times as large (2,000
books) and prints the timing of every read as `GRAPH-TIMING`.

Measured (ms, median of five reads after the aggregates were computed; the first read, which computes them, in brackets
where it differs; response size in brackets):

| read | live size (230 books) | 2,000 books |
|---|---|---|
| map, all kinds, `perBook` 8 | 57 (first 1,220; 0.6 MB) | 188 (first 13,900; 1.1 MB) |
| map of a collection of 40 books | 27 (first, computed for the scope: 270) | 40 (first 3,100) |
| map, one kind: `SHARED_CONCEPTS`, `BUILDS_ON` | 29, 30 | 93, 113 |
| map, one kind: `OVERLAP`, `CITES` (from the aggregates) | 23, 16 | 69, 103 |
| dependencies, depth 1 or 2 | 263 to 279 | 616 to 660 |
| concept map of a book (60 or 200 concepts) | 30 to 36 | about 55 to 70 |
| neighbourhood of the most related concept | 40 | about 90 |

The numbers move by tens of percent with the load of the machine.

## Rules

- A writer of concepts, mentions or relations of a ready book MUST make the book not ready first and ready again after
  (`IndexingProgress.setDiscoveryReadiness`), as every stage does. Reason: the cached aggregates of `BookPairs` are versioned
  by the readiness rows only. One writer does not: when `ConceptLinker` merges concepts it re-points the mentions and links
  of other, ready books, and the aggregates show the merge after the next readiness change or after 15 minutes at the latest.
- `BuildsOn` is the only definition of "builds on"; the map and the dependencies MUST use it. Reason: the two views would
  otherwise disagree about the same pair of books.
- A new edge kind MUST say its direction and give `strength` in 0 to 1 and the cut rule it is under. Reason: the screen draws
  all kinds with one code path.
