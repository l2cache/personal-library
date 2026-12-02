# Passage search

The retrieval port that finds the passages (chunks) of the library that match a query, inside a scope and one embedding
space. Module `retrieval` (depends on `shared`, `processing`, `organization`, `model`). Whatever answers a question from the
library builds on it.

## Code locations

- Public (package `retrieval`): `PassageSearch`, `PassageScope`, `SearchOptions`, `Passage`.
- `retrieval/internal/JdbcPassageSearch` - the implementation; `UnionPool` (the hybrid pool), `PoolProperties` (its 40/20 settings).
- Tests: `PassageSearchIT` (scope filtering, ordering, readiness, kinds, the pool), `UnionPoolTest` and `UnionPoolIT` (the pool, the similarity of full-text-only passages, short keyword queries), `PassageSearchTimingIT` (300 books x
  1,500 chunks).

## Port

```java
List<Passage> vector(PassageScope scope, float[] queryVector, SearchOptions options);
List<Passage> vector(PassageScope scope, String queryText, SearchOptions options);   // embedded as a query
List<Passage> fullText(PassageScope scope, String queryText, SearchOptions options);
List<Passage> hybrid(PassageScope scope, String queryText, SearchOptions options);
List<Passage> hybrid(PassageScope scope, String queryText, float[] queryVector, SearchOptions options);
Map<UUID, Double> similarities(float[] queryVector, SearchOptions options, Collection<UUID> chunkIds);  // cosine, one statement
```

- **Scope** (`PassageScope`): `Books(ids)`; `BooksWhere(predicate)` - a condition on `cs.book_id`, for example
  `CollectionMembership.predicate(collectionId, "cs.book_id", "scope_")` (parameter names start with `scope_`);
  `Span(bookId, textGeneration, charStart, charEnd)` - the chunks whose core starts inside a section's range (a parent's
  range includes all its descendants; a chunk of another text generation is not in the scope); `Library()`.
- **Space**: `SearchOptions.spaceKey` (null: the active space). Only books that are **ready in that space** are searched,
  in every kind of search, so the legs of a hybrid search cover the same books and vectors never mix.
- **Options**: `limit`, `candidates` (the size of the hybrid pool; the legs share it), `kinds` (default: everything except `BIBLIOGRAPHY`).
- **Passage**: chunk id, book, section (id, kind, title, heading path), text, `charStart/coreStart/charEnd` (the core is
  the passage's own part), PDF pages and printed labels, `score`, and the rank in each leg.

Results are in descending score. Scores are cosine similarity (vector and hybrid) or `ts_rank_cd` (full text). The hybrid
search returns the **candidate pool**, not a fusion of rankings: the best `vector-candidates` (default 40) passages of the
vector leg and the best `text-candidates` (default 20) of the full-text leg, a passage found by both counted once, ordered by
each passage's cosine similarity to the query, ties in the order of the vector leg and then of the full-text leg. The legs
gather candidates and do not rank them against each other, so a passage that only the full-text leg found takes its place
by its own similarity (read in one `SELECT` over `chunk_embedding` by chunk id, `PassageSearch.similarities`), and an
exact-term passage is in the pool whatever the vector leg thought of it. `passage.vectorRank` and `textRank` say where each
leg put the passage (null: not in the leg's share of the pool). `SearchOptions.candidates` (60) is the size of the pool and
`limit` cuts it; a pool of another size takes the legs in the same proportion (120: 80 and 40). The settings are
`personal-library.retrieval.pool.vector-candidates` and `text-candidates` (`PoolProperties`). The evaluation harness's
`R2.union` is the reference definition ([retrieval-evaluation.md](retrieval-evaluation.md)); the harness's own parity
check (the share of questions whose `R2.union` pool equals production's, in every evaluation report) compares the two.
`check` does not run it: it needs the evaluation database. The pool is smaller than 60 when the full-text leg finds
fewer than 20 passages or its passages are already among the vector leg's 40 (a query without words: exactly 40).

## How it runs

1. The scope is resolved to the **books** it holds that are ready in the space, with their chunk counts (one query on
   `chunk_set`, once per book, not per chunk).
2. Vector leg. A small scope (up to `personal-library.retrieval.exact-scan-limit`, 3,000 chunks) and every `Span` scope
   are searched **exactly**: every vector of the scope is compared (`ORDER BY distance + 0` keeps the planner away from the
   HNSW index). A larger scope uses the space's HNSW index with the books as a condition of the index scan
   (`chunk_embedding.book_id`), `hnsw.iterative_scan = relaxed_order`, `hnsw.max_scan_tuples = 200,000` and
   `hnsw.ef_search = min(1000, max(200, candidates x 4))` set per statement, and asks the index for up to 20,000 candidates
   before the kind filter (`kinds`) is applied. **A search returns `limit` rows whenever that many matching rows exist:**
   when the approximate pass returns fewer (a selective `book_id` list or kind makes the iterative scan stop early) the exact
   scan runs instead. `PassageSearchRecallIT` asserts this for a rare kind, a selective scope and a Span, and agreement of
   at least 8 of 10 with the exact result.
3. Full-text leg: the question is cut to at most 32 distinct words first (a 20,000-word question never reaches the parser;
   user text can not cause an SQL error). `websearch_to_tsquery` (every word) when every word occurs in the scope; otherwise
   any word (`to_tsquery` with OR) over the **rarest** words (by match count in the scope, capped at 2,000 counted), with the
   scope filters (books, kinds, Span `core_start`) applied **before** the candidate cap of 5,000, so the pool is not biased
   to early books; a query of only common words uses up to 20,000 candidates.
4. The pool in memory: the vector leg's best, the full-text-only passages with their similarity (one statement), sorted by
   similarity (`UnionPool`). The two legs run one after the other in `hybrid` (the retriever runs them at the same time).

A query vector whose size is not the space's is refused (`IllegalArgumentException`).

## Timing

The current figures are in "Timing with 1,024 dimensions" below; the 64-dimension figures that follow were measured earlier.

`PassageSearchTimingIT`: 300 books x 1,500 chunks = 450,000 chunks in a 64-dimensional space (the real spaces have 1,024
or 1,536 dimensions, so the index and the exact scans are smaller and faster here than in life), one HNSW index, Testcontainers
PostgreSQL 18 with pgvector 0.8.7 on the development machine. Median of 15 runs, top 10: vector over the whole library 9 ms;
vector in 10 books (15,000 chunks, exact scan) 43 ms; vector in 1 book 11 ms; full text with a rare word 4 ms; full text with
common words that need the any-word fallback 35 ms; hybrid over the whole library 30 ms. Seeding took about a minute and the index build 30 s. The test asserts only a loose bound
(median hybrid under two seconds); the unscoped vector query is also checked with `EXPLAIN` to use the space's HNSW index.
Measured 2026-12-02 on the development machine (450,000 chunks, 15 runs each), before and after the candidate pool (R2b): hybrid over the whole library 3,986 ms before and 4,305 ms after, full text with the common words of the test 7,957 and 9,112 ms, vector over the whole library 38 and 11 ms. The two-second bound was not met before the pool either (the full-text leg over a word found in every chunk dominates, the pool adds one statement of at most 20 chunk ids: no measurable cost); `ScopedSearchTimingIT` (90,000 chunks) passes, the entire library of 60 books retrieves in a median of 794 ms.
Before the scope was resolved to books first, a scoped vector search returned **no rows** (the index scan could not see the
join condition) and the any-word fallback took 1.6 s; both are covered by the tests now.

## Timing with 1,024 dimensions

`PassageSearchScaleIT` (opt-in: `PL_PERF=1 .\gradlew.bat test --tests "*PassageSearchScaleIT" -i`): 60 books x 1,500 chunks =
90,000 chunks in a 1,024-dimension space, HNSW built in 174 s, Testcontainers PostgreSQL 18 with pgvector 0.8.7 on the
development machine, top 10. "First" is the first query after the index build, "warm" the median of the following ones.
A truly cold start (after a restart of the database, vectors read from disk) cannot be reproduced inside the test; a
cold exact scan of 60,000 chunks was measured at 5.7 s once, so the exact path is kept for small scopes only.

| Scope | Exact first / warm | Approximate first / warm |
|---|---|---|
| 1 book (1,500 chunks) | 65 ms / 29 ms | 20 ms / 17 ms |
| 10 books (15,000) | 202 ms / 224 ms | 157 ms / 138 ms |
| 45 books (67,500) | 279 ms / 307 ms | 47 ms / 15 ms |
| whole library (90,000) | 372 ms / 431 ms | 55 ms / 19 ms |

Full text with two common words over the library: 103 ms / 93 ms. Exact cost grows with the scope; the approximate path
is faster from about 10 books on, so the exact threshold is 3,000 chunks (see the scoped timings below), and the exact scan remains the
fallback when the index under-fills.

## Timings per scope kind

`ScopedSearchTimingIT` (tag `timing`; `.\gradlew.bat timingTest --tests "*ScopedSearchTimingIT"`, about 5 minutes, not
part of `check`) measures scope resolution and the whole retriever (query embedding by the stub, hybrid legs,
neighbours, citation data) on 60 books x 1,500 chunks (90,000 chunks, 1,024 dimensions, HNSW built), default settings,
limit 10. Median of 15 runs, in ms, measured on an otherwise idle machine:

| Scope | resolve | retrieve |
|---|---|---|
| section (1 section) | 7 | 17 |
| chapter (3 sections) | 6 | 18 |
| one book (1,500 chunks) | 3 | 23 |
| selected 10 books | 2 | 125 |
| collection of 10 books | 9 | 120 |
| selected 45 books | 2 | 512 |
| entire library (60 books) | 2 | 668 |
| entire library + relevance filter (stub decision) | - | 674 |

Before the review fixes the 10-book scope took 515 ms (45 books 332, library 366 in a run that shared the machine; 546
and 630 in a quiet one, so the large scopes are not slower than before). **Cause of the 10-book cost, by measurement:**
the retriever probed each book that had no passage in the pool with a search of its own, ten statements of a full-text
count plus a vector scan each; probing is gone (a book that is not in the pool has nothing that competes, and is
reported as "without evidence"), and the two legs now run at the same time. The vector leg was also measured alone,
exact against HNSW per number of books (median ms; leg timings below, in `ScopedSearchTimingIT`):

| Books | vector exact | vector HNSW | full text |
|---|---|---|---|
| 1 | 11 | 10 | 9 |
| 2 | 20 | 16 | 9 |
| 5 | 46 | 34 | 48 |
| 10 | 84 | 69 | 88 |
| 20 | 96 | 62 | 219 |
| 45 | 198 | 63 | 518 |

The exact scan costs about 6 microseconds a chunk and HNSW about the same up to 15,000 chunks, so the exact limit is now
3,000 chunks (it was 10,000); beyond it HNSW is never slower. A scope of 2 to 10 selected books costs 17 to 125 ms warm
(about 60 ms of the 125 ms at 10 books is each leg, the legs overlapping). **What is left**: the full-text leg grows
with the scope (518 ms at 45 books), because the any-word fallback counts the matches of each term in the scope; a
small scope (up to 20,000 chunks) now counts all terms in one pass, a larger one still counts term by term. A library
search is 668 ms of which almost all is that leg; a cheaper count (statistics, or counting only up to a cap in the
index) would make the library scope faster.

Separately, resolving a 3,000-book library took 5 to 20 seconds before the review fixes: the readiness lookup compared
every row with a text array that PostgreSQL parsed again for each row (`= ANY (CAST(:ids AS uuid[]))` in a sequential
scan). Membership tests of id lists are now `= ANY (SELECT unnest(CAST(... AS uuid[])))`, evaluated once; `LargeScopeIT`
resolves and searches 3,000 books in well under a second.
