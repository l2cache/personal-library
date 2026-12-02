# OVERLAP stage: what books share, and readiness for discovery

The indexing stage that finds the sections two books of the library have in common and then marks the book *ready for
discovery*. Module `knowledge` (`knowledge/internal/OverlapStage`); the concepts it uses for the topic are in
[concept-graph.md](concept-graph.md). The stage runs after `LINK_KNOWLEDGE` and only enriches the book.

## Code locations

- `knowledge/internal/OverlapStage`, `KnowledgeRules` (`MAX_ANCHORS`, `MATCHES_PER_ANCHOR`, `MATCH_SIMILARITY`,
  `MAX_CONFIRMED_PAIRS`, `OVERLAP_GROUP`, `PASSAGE_CHARS`, `TOPIC_CANDIDATES`, `SAMPLE_PAIRS`, `BOOKS_PER_SEARCH`), `KnowledgeLocks`.
- `processing/StageBusyException`, `ProcessingService.runSoon` (the waiting for the turn, see "One run at a time").
- `knowledge/BookOverlaps` (public read port), `knowledge/KnowledgeGraph.discoveryReady/readiness/discoveryReadyBooks`.
- `catalog/IndexingProgress.setDiscoveryReadiness`, `catalog/BookCardProjector` (card column `discovery_ready_at`).
- Decision `prompts/knowledge/section-overlap`; tables `section_overlap`, `book_overlap`, `overlap_check`,
  `book_discovery_readiness`; column `book_card.discovery_ready_at`.
- Tests: `OverlapStageIT`, `DiscoveryReadyIT`, `OverlapCandidatesIT` (the single pass against the search of one book at a time),
  `OverlapTurnIT`, `KnowledgeTurnTest` (the turn); timing: `OverlapCandidatesTimingIT` (`timingTest`, not part of `check`).

## Flow

1. **Candidates, no model.** Up to `MAX_ANCHORS` = 300 chunks of the book, spread evenly over its own text, are compared with
   every chunk of each other book that is ready for discovery, in the active embedding space. The `MATCHES_PER_ANCHOR` = 2
   nearest chunks of a book at a cosine similarity of at least `MATCH_SIMILARITY` = 0.75 are matches; the matches of two
   sections are a candidate pair of sections. The comparison is exact, not an index scan, which could miss a book that is a
   small part of the library. It is one pass per `BOOKS_PER_SEARCH` = 250 books (`OverlapStage.matches`): the chunks of those
   books (sections of kind part, chapter, section or appendix) are scanned once, each is compared with the 300 anchors, only the
   rows within the distance are kept, then the nearest `MATCHES_PER_ANCHOR` per anchor and book (ties: lower chunk id). The
   statement has a fixed shape (see "The plan of the candidate search"). The outline and
   the title of a book are loaded only when it has matches.
2. **Confirmation.** The best `MAX_CONFIRMED_PAIRS` = 12 section pairs of two books, by the sum of the similarities of their
   matches, go to the decision `knowledge/section-overlap` (in groups of `OVERLAP_GROUP` = 6, online): a rubric score of how
   much the two representative passages say the same (`min-level: overlapping`; the levels are `same-topic`,
   `overlapping` and `near-duplicate`) and, among the concepts both sections mention, the one they are about (or OTHER). A
   pair below the level is not stored but remembered in `overlap_check` with a hash of both passages, so it is not asked again
   while neither changes. The hash is also the item key of the decision, so section pairs whose representative passages
   and shared concepts are identical (a foreword or copyright page repeated in a book, or in two editions) make one item:
   it is asked once and every one of those pairs gets the verdict. No generation call.
3. **Result.** `section_overlap` for each confirmed pair (level, mean similarity of the sampled chunk pairs, topic concept and
   label; when the decision names no concept the label is made of the two headings), `book_overlap` for each pair of books
   with at least one pair of sections (score and the shares of each book that are shared). A pair of books is stored once
   (`book_a < book_b`). A book that becomes ready later finds the pairs with the earlier ones in its own run, because only
   ready books are compared; one run at a time (below).

A run that repeats asks no new question ("N asked, M remembered"). A book with no text of its own finishes `SKIPPED` and is not
ready. A pair the model refused or answered invalidly is not an answer and is not remembered: the stage writes what it has,
ends degraded ("N pairs could not be decided") and the engine runs it again. The result line ends with the duration of the
run in milliseconds.

The stage reads the other books without their text: it loads where the chunks lie (`BookIndex.contentOutline`: sections, pages,
hashes, extent) and the text of only the chunks of the pairs it sends to the decision. The text generations of the books it
compared are read when it starts and held (`FOR SHARE`) when it commits; if one changed in between, the stage fails and runs
again instead of writing section ids of text that is gone. The memory of a pair is keyed by the passages in the order of the two
books (`book_a < book_b`), whichever of them is being processed.

### Timing of the candidate search

`OverlapCandidatesTimingIT` (300 anchors, 1,024-dimension vectors, 120,000 chunks, 2 CPUs of a test container), the search of
one book at a time against the single pass:

| Library | One book at a time | Single pass |
|---|---|---|
| 240 books of 500 chunks | 110 s | 24 s |
| 2,000 books of 60 chunks | about 108 s (100 books measured, multiplied) | 23 s |

The work is the 300 x 120,000 distance computations in both; the single pass reads every vector once instead of once per
anchor and drops the per-book statement, the per-book outline and the per-book title query. The cost grows linearly with the
number of chunks of the library, not with the number of books. An earlier run on random vectors with the vector index
present measured 139 s against 100 s. These small, clean databases did not show the plan problem below.

### The plan of the candidate search

A copy of the live database (122,000 chunks of 280 books, `chunk_embedding` 1.9 GB, `shared_buffers` 512 MB, `work_mem` 4 MB,
`max_parallel_workers_per_gather` 2, generic plan as the application's prepared statement gets it) showed that the first form
of the statement (a plain join of the chunks with the anchors) was planned by estimate, which is far off for `= ANY (array)`:
the 300 anchors were estimated at 10 rows, so the planner made the anchors the outer side of a nested loop and the
~100,000 chunks of the books a `Materialize` that spilled to a temp file and was read again once per anchor, and every one of
those comparisons detoasted the 4 KB vector again. One batch of 250 books took 214 s for a book of 2,267 chunks (300 anchors;
139 s for a book of 194 chunks, 194 anchors), 238,000 temp blocks read, 260 million buffer hits and 21 million reads; on the
live host, with other work and two batches, no run finished.

The statement now fixes the order whatever the estimates are, without planner settings: the anchors are a
`MATERIALIZED` CTE (read once, 300 vectors in memory); the chunks of the books are a subquery with `OFFSET 0` (it cannot be
pulled up into the join), so they are the outer, driving side and are read once; each of their rows is compared with the
anchors in a `LATERAL` subquery with `OFFSET 0`; `subvector(embedding, 1, d)` makes the chunk's vector an in-memory copy once
per chunk, so the 300 comparisons do not detoast it each time (the detoasting alone was a factor 7 of the 7.5 s against
50 s). The result is the same rows (compared on the live copy, and `OverlapCandidatesIT` against the search of one book at a
time).

| Book (anchors) against 250 other books, live copy | First form | Now |
|---|---|---|
| 194 chunks (194 anchors) | 139 s, temp 753 blocks written | 7.5 s, no temp |
| 2,267 chunks (300 anchors) | 214 s, temp 238,051 blocks read / 737 written | 12.2 s, no temp |

A library of 280 books takes two statements (250 + the rest). The comparison is CPU bound (20 to 30 million distances per
book); the plan has no sort or hash of the big side, and its memory is the 300 anchors (about 1 MB).

## One run at a time

Two books made ready at the same time would not see each other's overlap, so the stage runs for one book at a time in the
whole application (`KnowledgeLocks.overlap`, a *turn*; `LINK_KNOWLEDGE` has its own, `KnowledgeLocks.link`). A job that finds
the turn taken does not hold its worker: it throws `StageBusyException`, the engine queues the job again (`PENDING`, due
after the pause in `run_after`) without using an attempt and without `waiting_since` (no horizon: it is not an outside
service), and the worker takes another job. The summary reads "Waiting for its turn: the comparison of another book with the
library is running; N books are in line before this one"; the processing view shows the stage as `Waiting` (not failed, not
degraded).

The books that found the turn taken stand in a line in memory, in the order they first came; only the first may take the turn
when it is free, so newcomers do not overtake it. The first comes back after 15 s, the others after 60 s (a long line costs few
claims); when a run ends (`leave`, also after a failure) the first of the line is made due at once
(`ProcessingService.runSoon`), so the turn is not idle until a pause ends. A book that is silent for its pause plus 90 s (its
job deleted, a restart, all workers busy) loses its place and joins at the end when it returns. After a restart the line is
empty and the jobs that were queued come back by their `run_after`.

## Readiness for discovery

A book is ready for discovery when its `OVERLAP` stage is done for the text it has now: `book_discovery_readiness` holds the
embedding space and the text generation, `book_card.discovery_ready_at` the instant. It is cleared when the book's question
readiness is cleared and `ready` is true only for the generation the book has now, so a book whose text was extracted again is
not ready until the stages ran on the new text. The discovery features read it through `KnowledgeGraph.discoveryReadyBooks()` and
`readiness(bookId)`.

A book is ready whatever its extraction left unread, and the readiness says how much: `gaps` (parts whose model call failed
or whose answer was unusable), `skipped` (parts left unread because the book has more parts than the extraction reads, see
[concept-graph.md](concept-graph.md)) and `parts` (all the parts it was cut into). `partial` is true when `gaps` or `skipped`
is above zero, so that readiness is not read as full coverage. The book page shows "Ready for discovery · partly read" for such
a book with the detail "partly read: 10 of 50 parts not read" (the UI takes the numbers from the parts, so it follows the configured limit) and/or "N parts could not be read", and
"Discovery pending" while it is ready for questions and not yet ready for discovery. The numbers are written when OVERLAP
finishes, so a change to `OVERLAP_VERSION` refreshes them for the books already processed.

## API

- `GET /api/books/{id}/overlaps`: `{overlaps: [{other, score, sharedMine, sharedTheirs, sections: [{mine, theirs, level,
  score, similarity, topic, topicConceptId}]}]}`, seen from the book asked about; each side has the section, its heading path,
  PDF page and a `readerPath`; a side whose book has been cut into text again since the pair was computed has a path to the page
  without a highlight.
- `discoveryReadyAt` on `GET /api/books/{id}` and on every card of `GET /api/books` (and `discoveryGaps`, `discoverySkipped` and `discoveryParts` on the detail); `readiness` in
  `GET /api/books/{id}/knowledge`.
