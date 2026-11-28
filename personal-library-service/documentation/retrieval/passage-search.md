# Passage search

The retrieval port that finds the passages (chunks) of the library that match a query, inside a scope and one embedding
space. Module `retrieval` (depends on `shared`, `processing`, `organization`, `model`). Step 09 and later steps (scope
resolution, hybrid answer retrieval) build on it.

## Code locations

- Public (package `retrieval`): `PassageSearch`, `PassageScope`, `SearchOptions`, `Passage`.
- `retrieval/internal/JdbcPassageSearch` - the implementation.
- Tests: `PassageSearchIT` (scope filtering, ordering, readiness, kinds, fusion), `PassageSearchTimingIT` (300 books x
  1,500 chunks).

## Port

```java
List<Passage> vector(PassageScope scope, float[] queryVector, SearchOptions options);
List<Passage> vector(PassageScope scope, String queryText, SearchOptions options);   // embedded as a query
List<Passage> fullText(PassageScope scope, String queryText, SearchOptions options);
List<Passage> hybrid(PassageScope scope, String queryText, SearchOptions options);
List<Passage> hybrid(PassageScope scope, String queryText, float[] queryVector, SearchOptions options);
```

- **Scope** (`PassageScope`): `Books(ids)`; `BooksWhere(predicate)` - a condition on `cs.book_id`, for example
  `CollectionMembership.predicate(collectionId, "cs.book_id", "scope_")` (parameter names start with `scope_`);
  `Span(bookId, textGeneration, charStart, charEnd)` - the chunks whose core starts inside a section's range (a parent's
  range includes all its descendants; a chunk of another text generation is not in the scope); `Library()`.
- **Space**: `SearchOptions.spaceKey` (null: the active space). Only books that are **ready in that space** are searched,
  in every kind of search, so the legs of a hybrid search cover the same books and vectors never mix.
- **Options**: `limit`, `candidates` per leg, `kinds` (default: everything except `BIBLIOGRAPHY`).
- **Passage**: chunk id, book, section (id, kind, title, heading path), text, `charStart/coreStart/charEnd` (the core is
  the passage's own part), PDF pages and printed labels, `score`, and the rank in each leg.

Results are in descending score. Scores are cosine similarity (vector), `ts_rank_cd` (full text) or the sum of
`1 / (60 + rank)` over the legs (hybrid, reciprocal rank fusion); a passage found by both legs outranks one found by one.

## How it runs

1. The scope is resolved to the **books** it holds that are ready in the space, with their chunk counts (one query on
   `chunk_set`, once per book, not per chunk).
2. Vector leg. A small scope (up to 60,000 chunks) is searched **exactly**: every vector of the scope is compared
   (`ORDER BY distance + 0` keeps the planner away from the HNSW index, whose scan cannot see the join's scope condition
   and would return too few rows). A large scope uses the space's HNSW index with the books as a condition of the index
   scan (`chunk_embedding.book_id`), `hnsw.iterative_scan = relaxed_order`, and over-fetches candidates for the kind filter.
3. Full-text leg: `websearch_to_tsquery` (every word); when nothing matches, any word of the query (`to_tsquery` with OR),
   ranking at most 5,000 matches so that a query of common words stays fast.
4. Fusion in memory of the two ranked lists.

A query vector whose size is not the space's is refused (`IllegalArgumentException`).

## Timing

`PassageSearchTimingIT`: 300 books x 1,500 chunks = 450,000 chunks in a 64-dimensional space (the real spaces have 1,024
or 1,536 dimensions, so the index and the exact scans are smaller and faster here than in life), one HNSW index, Testcontainers
PostgreSQL 18 with pgvector 0.8.7 on the development machine. Median of 15 runs, top 10: vector over the whole library 9 ms;
vector in 10 books (15,000 chunks, exact scan) 43 ms; vector in 1 book 11 ms; full text with a rare word 4 ms; full text with
common words that need the any-word fallback 35 ms; hybrid over the whole library 30 ms. Seeding took about a minute and the index build 30 s. The test asserts only a loose bound
(median hybrid under two seconds); the unscoped vector query is also checked with `EXPLAIN` to use the space's HNSW index.
Before the scope was resolved to books first, a scoped vector search returned **no rows** (the index scan could not see the
join condition) and the any-word fallback took 1.6 s; both are covered by the tests now.
