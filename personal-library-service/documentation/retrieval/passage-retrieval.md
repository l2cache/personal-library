# Passage retrieval (scoped search with citation data)

`PassageRetriever` turns a question and a `SourceScope` into passages with everything a citation needs. It sits on top
of [PassageSearch](passage-search.md) and [scopes](scopes.md). Module `retrieval` (depends on `shared`, `catalog`,
`processing`, `organization`, `model`).

## Code locations

- Port `retrieval/PassageRetriever` (`retrieve(Request)`, `retrieve(query, ScopeResolution, settings, CallContext)`);
  `RetrievalSettings`, `RetrievalResult`, `FoundPassage`, `RrfFusion`.
- `retrieval/internal`: `DefaultPassageRetriever`, `Diversifier`, `NeighbourExpander`, `PassageText`, `RelevanceFilter`,
  `PassageRelevanceStubDecider`. Decision file `prompts/answer/passage-relevance.md`.
- `retrieval/web/SearchController`: `POST /api/search/passages`, `GET /api/search/defaults`.
- Tests: `PassageRetrieverIT`, `SearchApiIT`, `DiversifierTest`, `PassageTextTest`, `RrfFusionTest`;
  `ScopedSearchTimingIT` (tag `timing`), `PassageSearchLiveTest` (tag `live`).

## Pipeline

1. Resolve the scope (unusable: outcome `SCOPE_UNUSABLE`, no model call).
2. Embed the query as a QUERY (logged in `llm_call` with the trace id); skipped for FULL_TEXT mode. A query over 2,000
   characters is cut (note `QUERY_TRUNCATED`); over 20,000 is refused (400). Any text is safe: it is never interpreted as
   query syntax.
3. Hybrid retrieval in the active space (`PassageSearch` legs, weighted reciprocal rank fusion) into a pool of
   `candidates`.
4. Per-book diversification in multi-book scopes (`perBookMin` slots per book with a candidate, `perBookMax` cap; books
   that did not reach the pool are probed).
5. Optional relevance filter: a classification decision (`answer/passage-relevance`, yes-no per passage) over the first
   `maxCandidates` passages, with the decision memo; threshold from settings or the decision file (`accept-at` 0.60).
   Dropped passages are reported with their probability; `minKept` keeps the most probable ones anyway.
6. Neighbour expansion: `neighbours` chunks each side within the same section, overlap not counted twice, merged runs
   up to `maxMergedChunks`.
7. Citation data per passage: book (title, authors, edition), place (heading trail with kinds), PDF pages and printed
   labels, char range and text generation, scores and ranks. What is missing is listed in `gaps` (`NO_PRINTED_PAGE`,
   `NO_EDITION`, `NO_AUTHOR`, `NO_CHAPTER`, `SECTION_KINDS_UNKNOWN`), never invented.

## RetrievalSettings (version 1)

Defaults: mode HYBRID, limit 10 (max 50), candidates 60 (max 200), vectorWeight 1, textWeight 1, rrfK 60, diversify
true, perBookMin `min(2, limit)`, perBookMax half the limit rounded up, neighbours 1 (max 3), maxMergedChunks 5,
includeBibliography false (contents and index never), relevance off (when on: maxCandidates 20 and at least the limit,
minKept 0, vendor typesafe). Invalid values are 400.

## Stub vendor

`PassageRelevanceStubDecider`: probability = 0.10 + 0.85 x the share of the question's words of 4 or more letters found
in the passage. Deterministic, used by tests and e2e.

## Timings

Measured by `ScopedSearchTimingIT` (`.\gradlew.bat timingTest --tests "*ScopedSearchTimingIT"`, not part of `check`);
results per scope kind are in [passage-search.md](passage-search.md#timings-per-scope-kind).
