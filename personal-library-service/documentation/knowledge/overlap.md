# OVERLAP stage: what books share, and readiness for discovery

The indexing stage that finds the sections two books of the library have in common and then marks the book *ready for
discovery*. Module `knowledge` (`knowledge/internal/OverlapStage`); the concepts it uses for the topic are in
[concept-graph.md](concept-graph.md). The stage runs after `LINK_KNOWLEDGE` and only enriches the book.

## Code locations

- `knowledge/internal/OverlapStage`, `KnowledgeRules` (`MAX_ANCHORS`, `MATCHES_PER_ANCHOR`, `MATCH_SIMILARITY`,
  `MAX_CONFIRMED_PAIRS`, `OVERLAP_GROUP`, `PASSAGE_CHARS`, `TOPIC_CANDIDATES`, `SAMPLE_PAIRS`, `BOOKS_PER_SEARCH`), `KnowledgeLocks`, `KnowledgeProperties` (`overlap-concurrency`, `overlap-search`,
  `overlap-neighbours`, see "The search through the chunk index" and "Several books at once").
- `processing/StageBusyException`, `ProcessingService.runSoon` (the waiting for the turn, see "Several books at once").
- `knowledge/BookOverlaps` (public read port), `knowledge/KnowledgeGraph.discoveryReady/readiness/discoveryReadyBooks`.
- `catalog/IndexingProgress.setDiscoveryReadiness`, `catalog/BookCardProjector` (card column `discovery_ready_at`).
- Decision `prompts/knowledge/section-overlap`; tables `section_overlap`, `book_overlap`, `overlap_check`,
  `book_discovery_readiness`; column `book_card.discovery_ready_at`.
- Tests: `OverlapStageIT`, `DiscoveryReadyIT`, `OverlapCandidatesIT` (the single pass against the search of one book at a time,
  the search through the chunk index against the single pass), `OverlapConcurrencyIT` (books ready together, every pair
  compared once), `OverlapTurnIT`, `KnowledgeTurnTest` (the turn); timing: `OverlapCandidatesTimingIT`, `OverlapIndexTimingIT`
  (`timingTest`, not part of `check`).

## Flow

1. **Candidates, no model.** Up to `MAX_ANCHORS` = 300 chunks of the book, spread evenly over its own text, are compared with
   the chunks of each other book that is ready for discovery, in the active embedding space. The `MATCHES_PER_ANCHOR` = 2
   nearest chunks of a book at a cosine similarity of at least `MATCH_SIMILARITY` = 0.75 are matches; the matches of two
   sections are a candidate pair of sections. Which chunks are compared is the setting `overlap-search`: `INDEX` (the default)
   takes the sections that hold one of the nearest chunks of an anchor (`K`: at least `overlap-neighbours` = 200, growing with the library up to
   `overlap-neighbours-max` = 1,000, see "The search through the chunk index"),
   found through the chunk index, and compares the chunks of those sections exactly (`candidateSections`, `matchesInSections`); `EXACT` compares
   every chunk of every ready book with the anchors in one pass per `BOOKS_PER_SEARCH` = 250 books (`OverlapStage.matches`). Both
   keep the nearest `MATCHES_PER_ANCHOR` per anchor and book (ties: lower chunk id) among sections of kind part, chapter,
   section or appendix. The outline and the title of a book are loaded only when it has matches.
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
   (`book_a < book_b`). Of two books, the one that becomes ready later compares the pair, see "Several books at once".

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

## The search through the chunk index

The exact search reads every vector of the library for every run, so its cost grows with the library. With `overlap-search:
INDEX` the stage asks the HNSW index of the space (the same partial index the passage search uses) for the
`K` nearest chunks of each anchor (below), keeps those within the match distance that lie in a section of the compared
kinds of a book that is ready, and takes the pair (section of the anchor, section of the chunk) as a candidate. The chunks of
those sections are then compared with the anchors of the section exactly, with the statement shape of `matches` (see "The plan
of the candidate search"); the result is the same `Match` rows, so `pairsOf` and everything after it are unchanged. For a
library with no more chunks than `K` the candidates are every section and the result equals the exact search.

`K` grows with the library (`OverlapStage.neighbours`): one per 1,000 chunks of the books that have embeddings in the active space, ready
for discovery or not (the chunk counts of their current chunk sets, from `chunk_set` and `book_embedding_state`, one row per
book, nothing is counted), at least `overlap-neighbours` (200) and at most `overlap-neighbours-max` (1,000). The
result line names it ("from the 200 nearest chunks of each anchor", or "from the exact search"). `ef_search` is twice `K`
between 100 and 1,000, which holds up to the cap.

How the index is asked matters more than the neighbour count (`OverlapStage.candidateSections`):

- The condition on the index scan is only "not this book". A condition `book_id = ANY (list of the ready books)` made the planner
  scan and sort all the vectors of the space (0.8 s for one anchor on the live copy) instead of using the index (1.5 ms); the
  books that are not wanted are dropped from the neighbours found. The ready books are a later condition on the result.
- The scan is iterative (`hnsw.iterative_scan = relaxed_order`, `hnsw.max_scan_tuples`), and sorting and bitmap scans are switched
  off for that statement (transaction-local), so that no estimate can turn it into a scan of every vector.
- Spaces above 2,000 dimensions are asked on the `halfvec` cast the index is built on (`EmbeddingSpaces.sqlType`).

What `K` has to cover are the nearest chunks of the whole space, not only those of the books that are compared: the chunks of
books that are not ready for discovery and of sections of the kinds that are not compared (front matter, index, bibliography)
are among the `K` nearest and are dropped afterwards, and so are the near-twins of an anchor in other books. A library with many
noisy copies of the same text therefore needs a larger `K` for the same sections, and a pair is lost when more than `K` chunks
of other books are nearer to the anchor than the chunk that matches. `overlap-search: EXACT` is the reference and the fallback;
`K` costs about 2 ms per anchor per 100 neighbours on a library of 122,000 chunks.

Scale evidence: a review copy eight times the live library (976,000 chunks, 2,088 books, with noisy near-twins) found 4,718 of
5,145 matches with a fixed `K` of 200 (8.3% missed) and all of them with `K` = 1,000, at about 9 s per book against 60 to
107 s for the exact search. This is why `K` follows the size of the library and the cap is 1,000.

### Measured on a copy of the live library

122,000 chunks, 280 books (261 ready), 10,960 confirmed section pairs, `shared_buffers` 512 MB, `work_mem` 4 MB.

Recall of `INDEX` against the exact search, 12 books of every size class (10,895 candidate section pairs; 3,016 of them are the
best 12 of a pair of books, the ones that reach the decision), and against every confirmed pair (the book that became ready
later is the one whose anchors are searched):

| `K` | candidate pairs | best 12 per pair of books | pairs with two or more matching chunks | confirmed pairs (10,960) | search time per book |
|---|---|---|---|---|---|
| 25 | 88.7 % | 87.7 % | 94.9 % | | 3.2 s (first, cold cache) |
| 50 | 97.2 % | 97.1 % | 99.6 % | 96.4 % | 0.6 s |
| 100 | 99.94 % | 99.87 % | 100 % | 99.73 % | 0.8 s |
| 200 | 100 % | 100 % | 100 % | 99.991 % (1 pair of 10,960) | 1.5 s |
| 400 | 100 % | 100 % | 100 % | | 2.3 s |

The floor `overlap-neighbours` is 200, and `K` is 200 for this library. For each of the 12 books `INDEX` (`K` = 200) found as many matches as the exact search (12 of 12).

Time of the candidate search of one book (300 anchors against the other 261 ready books), the same 12 books, the exact search in
its fixed shape against `INDEX` with `K` = 200 (nearest chunks, then the exact chunks of their sections):

| Chunks of the book | 123 | 223 | 340 | 425 | 697 | 1,088 | mean of the 12 |
|---|---|---|---|---|---|---|---|
| `EXACT` | 3.9 s | 6.2 s | 9.1 s | 9.4 s | 8.5 s | 8.2 s | 7.7 s |
| `INDEX` | 0.7 s | 2.1 s | 3.8 s | 1.9 s | 2.8 s | 3.0 s | 2.1 s |

`EXACT` grows with the number of chunks of the library (every vector is read for each run); the index search visits a number of
vectors that depends on `K` (which grows slowly, one per 1,000 chunks), and the exact step only touches the chunks of the
candidate sections.

`OverlapIndexTimingIT` (`timingTest`, a 2-CPU test container with the default `shared_buffers` of 128 MB, random vectors of a
topic plus noise that have no real structure) measures both on seeded libraries and is a worst case for the index, not the
trend of a real library: on 120,000 chunks the nearest-chunk search took 21 to 24 s for 300 anchors (against 1 to 3 s on
the live copy), the exact step 20 to 25 s because the seeded vectors match each other in thousands of places, and the exact
single pass 31 s; on 400,000 chunks the nearest-chunk search took about 520 s (the index, 3 GB, built in 12 minutes, is far
larger than the cache). The search through the index reads the pages of the graph at random, so it is fast only while the
index is in memory (the live copy: 952 MB index, 512 MB `shared_buffers`, the rest in the operating system's cache): the
database host needs memory for the chunk index of the library, and `overlap-search: EXACT` is the setting to go back to.

A section vector (the mean of the vectors of the section's chunks, in a derived table with an HNSW index) was measured as
the prefilter first and not used: most sections are one to three chunks, but the confirmed pairs that are missed are those of
long sections, whose mean is far from the one passage they share; its recall of the confirmed pairs was 87 % with 40 neighbours
and 97 % with 160, against 99.7 % with 100 and 99.99 % with 200 chunk neighbours. The chunk is also what the match is defined
on (anchor chunk against chunk), and the index and the vectors already exist, so there is no derived table to keep in step with
the chunks.

## Several books at once

OVERLAP runs for several books at the same time (`personal-library.knowledge.overlap-concurrency`, default 4, changed without
restart for the next job that asks; the database has the CPUs of every worker to share). `KnowledgeLocks.overlap` is a
*turn* with that many places; `LINK_KNOWLEDGE` has its own turn (`KnowledgeLocks.link`, `link-concurrency`, default 4; see
[concept-graph.md](concept-graph.md#several-books-at-once)). A job that finds no free place does
not hold its worker: it throws `StageBusyException`, the engine queues the job again (`PENDING`, due after the pause in
`run_after`) without using an attempt and without `waiting_since` (no horizon: it is not an outside service), and the worker
takes another job. The summary reads "Waiting for its turn: the comparison of another book with the library is running (4 at a
time); N books are in line before this one"; the processing view shows the stage as `Waiting` (not failed, not degraded).

The books that found the turn full stand in a line in memory, in the order they first came; a place goes to the first of the
line (as many as there are free places) before a newcomer. The first comes back after 15 s, the others after 60 s (a long line
costs few claims); when a run ends (`leave`, also after a failure) the first books of the line, as many as there are free places,
are made due at once (`ProcessingService.runSoon`). A book that is silent for its pause plus 90 s (its job deleted, a restart,
all workers busy) loses its place and joins at the end when it returns. After a restart the line is empty and the jobs that were
queued come back by their `run_after`.

### Every pair of books is compared once

Books that run side by side do not see each other's results, so the run itself guarantees that two books ready at the same time
are compared by one of them:

- A run compares the book with the books that are ready for discovery (for the text they have now) when it looks, first at its
  start and again whenever it has finished a round, until a look finds none it has not compared. The result line's "of M other books" counts the books held at the commit: compared, and still ready at the text that was
  compared. A book is compared again when its text generation now differs from the one
  its comparison read (it was cut again while this run went on); its earlier matches and pairs are dropped.
- The commit (the one transaction in which the stage writes `section_overlap`, `book_overlap` and the readiness) first takes the
  transaction advisory lock `OverlapStage.COMMIT_LOCK` (tried, not waited for: a commit that finds it taken gives its transaction
  up and pauses without a pooled connection, `CommitLocks`), so two commits are one after the other, and looks once more under it. If a
  book became ready since the last look (its commit came first) the transaction is given up (`LateBooks`, nothing is written) and
  the run compares that book and tries again. Otherwise the book becomes ready in that transaction, and a book whose commit comes
  later finds it ready.
- Of two books A and B that run side by side, the one that commits second finds the other ready and compares the pair; the one
  that commits first never saw the other as ready. So a pair is compared by the book that is ready later, as before, and
  never by both and never by neither; no table of compared pairs is needed because the readiness rows, written in the
  transaction that holds the lock, are that record.
- A book that runs again while it is ready (a changed stage version) clears its own pairs when it commits and writes them
  again for every ready book it compared, those that became ready while it ran included; two such books that commit one
  after the other each write the pair under the lock (the later write replaces the earlier, `clear` comes first), so no pair is
  written twice. A book whose text changed is not ready, and is found by the others only once it is ready again.

`OverlapConcurrencyIT` holds the runs of N books at the point just before their first commit (`OverlapStage.beforeCommit`), so
that all of them have compared with an empty library, and lets them commit: every pair has been compared once (the sum over the
runs of "of M other books" is N (N - 1) / 2) and N (N - 1) / 2 rows are in `book_overlap`, with the search through the index and
with the exact search; without the look under the lock it fails (no pair at all).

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
