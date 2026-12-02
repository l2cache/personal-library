# Passage retrieval (scoped search with citation data)

`PassageRetriever` turns a question and a `SourceScope` into passages with everything a citation needs. It sits on top
of [PassageSearch](passage-search.md) and [scopes](scopes.md). Module `retrieval` (depends on `shared`, `catalog`,
`processing`, `organization`, `model`).

## Code locations

- Port `retrieval/PassageRetriever` (`retrieve(Request)`, `retrieve(query, ScopeResolution, settings, CallContext)`);
  `RetrievalSettings`, `RetrievalResult`, `FoundPassage`, `RrfFusion`. Two reads without a search: `readChunks(resolution, chunkIds)`
  (the passages of named chunks) and `readSpan(resolution, book, charStart, charEnd, offset, limit)` (the chunks of a part of a
  book in reading order; characters 0-based, end exclusive). Both enforce the resolved scope (a chunk of another book or outside
  a section span is not returned, whatever the ids say), return every chunk as its own passage with citation data, and give
  `SCOPE_UNUSABLE` for a scope that cannot be used. They serve the summary and research intents ([../conversation/intents.md](../conversation/intents.md)).
- `retrieval/internal`: `DefaultPassageRetriever`, `UnionPool`, `PoolProperties`, `Diversifier`, `NeighbourExpander`, `PassageReranker`, `RerankProperties`,
  `PassageText`, `RelevanceFilter`, `PassageRelevanceStubDecider`. Decision file `prompts/answer/passage-relevance.md`.
- `retrieval/web/SearchController`: `POST /api/search/passages`, `GET /api/search/defaults`.
- Tests: `PassageRetrieverIT`, `PassageEvidenceIT` (ranking, floor, publisher matter, containment, generation change),
  `RerankIT` (the real retriever with a scripted stub reranker), `PassageRerankerTest`, `RelevanceHonestyIT`, `LargeScopeIT` (3,000 books), `SearchApiIT`, `DiversifierTest`, `PassageTextTest`, `UnionPoolTest`, `UnionPoolIT` (the pool against its definition, short keyword queries), `EvidenceFloorTest` (the floor before and after);
  `ScopedSearchTimingIT` (tag `timing`), `PassageSearchLiveTest` (tag `live`).

## Pipeline

1. Resolve the scope (unusable: outcome `SCOPE_UNUSABLE`, no model call).
2. Embed the query as a QUERY (logged in `llm_call` with the trace id); skipped for FULL_TEXT mode. A query over 2,000
   characters is cut (note `QUERY_TRUNCATED`); over 20,000 is refused (400). Any text is safe: it is never interpreted as
   query syntax.
3. Hybrid retrieval in the active space into the **candidate pool** (recommendation R2, measured in
   [retrieval-evaluation.md](retrieval-evaluation.md)): the best 40 passages of the vector leg and the best 20 of the
   full-text leg (`personal-library.retrieval.pool.vector-candidates` / `text-candidates`; the pool is `candidates`, 60, and
   another size takes the legs in the same proportion), each passage once, **ordered by its cosine similarity to the query**,
   also a passage only the full-text leg found (its similarity is read in one statement, `PassageSearch.similarities`); ties in
   the vector leg's order. The legs gather candidates, they do not rank against each other: the reranker orders the pool, and
   without it (disabled, no key, failed, paused: note `RERANKER_UNAVAILABLE`) the similarity order is what the caller gets.
   The former equal-weight reciprocal rank fusion is gone; `RetrievalSettings.vectorWeight`, `textWeight` and `rrfK` are
   still read and written (stored settings and the API keep their shape) and have no effect. The single-leg modes are that
   leg's best `candidates`. `FoundPassage.vectorScore` is the cosine of every pool passage, `textScore` the `ts_rank_cd` of
   the passages the full-text leg found, `vectorRank` and `textRank` the places in each leg's share of the pool.
3a. **Reranking.** The best `rerank.candidates` (default 60) passages of the pool, which holds only passages of the scope
   and of the allowed section kinds, are scored against the query by a reranking model (Voyage `rerank-2.5`, role
   `reranking`, see [../model/vendors-and-substitution.md](../model/vendors-and-substitution.md)). The model's relevance
   score replaces the similarity as the score of those passages (`FoundPassage.score`; `vectorRank`/`textRank` and the per-leg scores
   stay), and the pool is ordered by it, ties by the similarity order. Passages beyond the candidates (only when
   `rerank.candidates` is below the pool) follow in the similarity order. Everything after it (diversification; the relevance
   filter; neighbour expansion) works on that order. Which passages are *evidence* for the per-book places (step 4) is decided on
   the cosine similarities of the pool, before the reranker, so the reranker changes the order, not whether a book has
   something to say, and the same books qualify when the reranker is off or fails.
   A pool of one passage is not sent. One stage serves every caller of the retriever (answers, comparison, research tools,
   explain, discovery, the search page), so they all rerank unless their settings say otherwise.
   - **Bounded input.** A passage is cut to `rerank.max-document-chars` (4,000, never inside a surrogate pair) before it is
     sent (stored text and citations are unchanged; `rerank.truncated` counts the cut ones); at most the vendor's documents
     per request (1,000) and tokens per request (600K for `rerank-2.5`, the query counted once per document) are sent, fewer
     candidates when the tokens do not fit; the whole call, retries included, is bound by `rerank.timeout` (4 s).
   - **Breaker.** A call that fails by timeout, server error or I/O failure (codes `MODEL_CALL_TIMEOUT`, `MODEL_CALL_FAILED`) pauses
     the reranker for `rerank.pause` (30 s; 0 turns the breaker off): the searches in that time make no call, keep the similarity order and
     report `reranker paused after a failure: <the failure>`; the first search after the window tries again. A rejected key or a request
     that is too large does not pause it. The state is one value in memory, shared by all threads, lost at a restart.
   - **When it is on.** `RetrievalSettings.rerank` (null: follow the configuration; false: this search is not reranked;
     true: it is) over `personal-library.retrieval.rerank.enabled` (unset: on while the reranker's vendor can be called,
     that is with `PL_VOYAGE_API_KEY` or under the stub profile, and silently off without one; true: on, and a missing key is
     reported; false: off). Off means no call and no `llm_call` row. `vendor`, `model`, `candidates`, `max-document-chars`
     and `timeout` are in the same property group; they are application properties, not Settings-page values.
   - **Failure.** A call that fails (vendor error, rejected key, timeout, an answer that does not hold one number per
     passage) or a reranker that is asked for and cannot be called (no key) never fails the search: the passages stay in the
     similarity order, the result carries `rerank: {requested: true, applied: false, reason}` and the note
     `RERANKER_UNAVAILABLE` (also while the breaker has paused it), an answer's `report.rerank` repeats it, and the UI says so. The failed call has its `llm_call`
     row (status `ERROR`).
   - `rerank` in the result: `requested`, `applied`, `reason`, `candidates` (sent), `truncated`, `model`, `callId` (the
     `llm_call` row, purpose `SEARCH_RERANK`) and `millis`. Cost: about 0.5 s and $0.0017 per search at 60 passages; an answer can make several searches (a comparison one per author, research one per tool call, discovery one per group of books), each with its own reranker call.
4. Selection in multi-book scopes (`Diversifier`). **The final list is in score order and its rank is the position**;
   diversification decides only WHICH passages are in. Round r (r below `perBookMin`) guarantees the r-th best
   *evidence* passage of every book a place; the remaining places go to the best passages of the pool, at most
   `perBookMax` per book. A passage is **evidence** when its cosine similarity to the query is at least `perBookFloor`
   (default 0.05, a `RetrievalSettings` field, 0 to 1) times the best similarity of the pool (HYBRID mode, and only for a
   positive best similarity; in the single-leg modes membership of the pool is the evidence). The floor is relative, as
   it was, and rests on the similarity and never on the reranker's score, so a book qualifies in the same way with and
   without the reranker. **Why 0.05:** the floor used to be 0.3 times the best fused (reciprocal rank) score, which in
   practice kept almost everything of a 60-passage pool; on the 476 questions of the evaluation library
   (`retrieval-evaluation.md`, run `run-r2`, 3 books) it accepted 96.9 % of the passages of a pool, and 99.4 % of the
   books present in a pool had an evidence passage, every one of the 475 source passages included. The same 0.3 on cosine
   similarities would accept only 86.5 % of the passages and 73 % of the books (a ratio of similarities is a much tighter
   test than a ratio of rank scores), which would have turned the floor from a rarely-used guard into a filter. A floor of
   0.05 on the pool accepts 97.7 % of the passages and 97.9 % of the books and all source passages (0.08: 96.7 % and 96.1 %;
   0.1: 96.0 % and 94.5 %), so "no evidence" answers are about as frequent as before. The one deliberate difference: a
   passage that only the full-text leg found and whose similarity is under 5 % of the best (a shared word and nothing
   else) no longer qualifies; the fused score could not tell. **The floor is nearly a no-op guard:** with a best
   similarity of about 0.6 it rejects only passages under about 0.03, so it almost only keeps unrelated keyword hits out
   of a book's guaranteed places. It does not decide that the library holds no answer: a ratio cannot, and the vector
   leg always returns its nearest passages, so a question about something absent from the library still gets a full
   pool of weak passages. That decision rests, as before, on the relevance filter, strict mode and the claim check.
   `EvidenceFloorTest` shows the cases before and after (the figures above come from a measurement on the evaluation
   library, not from a test). Settings stored with an explicit `perBookFloor` of 0.3 (the former default) read it as the
   new ratio, which is stricter (a book may then be listed as without evidence sooner); set 0.05 to get the default. A
   book with no evidence passage gets no place and **contributes nothing**: it is listed in `booksWithoutEvidence`
   ("no relevant passage found in <book>", at most 200, `stats.missingBookCount` the total) with the note
   `NO_RELEVANT_PASSAGE_IN_BOOKS`. A comparison in strict mode (Steps 13 and 17) reads that list instead of padding the
   result. There is no per-book probing: the pool is the best `candidates` of the whole scope, so a book that is not in
   it has nothing that competes.
   Publisher matter (`PUBLISHER_MATTER`: copyright and credits, dedication, other-books advertisements, about the
   author or reviewers) is not evidence: the default kind policy leaves it out next to contents and index, like the
   bibliography. `includePublisherMatter` brings it back; a scope that is such a section includes it itself (note
   `PUBLISHER_MATTER_INCLUDED_BY_SCOPE`).
5. Optional relevance filter: a classification decision (`answer/passage-relevance`, yes-no per passage) over the first
   `maxCandidates` passages (default and clamp `max(20, limit)`, decided by the service), with the decision memo (key:
   decision file revision, requested and effective vendor and model, question, heading, text); threshold from settings
   or the decision file (`accept-at` 0.60). Each passage is **relevant**, **judged not relevant** (dropped, with its
   probability) or **not judged** (the decision refused or gave an invalid answer for it): a passage that could not be
   judged is kept, marked `NOT_JUDGED` with the reason, and counted in `relevance.unjudged` with the note
   `RELEVANCE_PARTLY_UNJUDGED`; it is never reported as not relevant. If the decision cannot run at all (vendor
   unavailable, key rejected, model not resolvable) the search is **not** failed after the paid embedding: the result is
   the unfiltered one with `relevance.applied: false`, the `reason` and the note `RELEVANCE_UNAVAILABLE`. The heading of
   the section is inside the untrusted-data boundary of the decision file. `minKept` keeps the most probable ones anyway.
6. Neighbour expansion: `neighbours` chunks each side within the same section, overlap not counted twice, merged runs
   up to `maxMergedChunks`.
7. Citation data per passage: book (title, authors, edition), place (heading trail with kinds), PDF pages and printed
   labels, char range and text generation (of the chunks returned, read in the same statement), scores and ranks. The
   citation data of all passages is read in one statement per kind (books, paths of the sections), not per passage;
   neighbours of another text generation than the hit are not used. What is missing is listed in `gaps` (`NO_PRINTED_PAGE`,
   `NO_EDITION`, `NO_AUTHOR`, `NO_CHAPTER`, `SECTION_KINDS_UNKNOWN`), never invented.

## RetrievalSettings (version 1)

`rerank` (default null, see step 3a) switches the reranker for one search. `rewriteQuery` (default true) is read by conversations, not by the retriever: with false a follow-up is searched as typed
instead of being condensed into a standalone query ([../conversation/answering-and-grounding.md](../conversation/answering-and-grounding.md)).

Defaults: mode HYBRID, limit 10 (max 50), candidates 60 (max 200; the pool of the two legs), vectorWeight 1, textWeight 1, rrfK 60 (these three no longer have an effect), diversify
true, perBookMin `min(2, limit)`, perBookMax half the limit rounded up, perBookFloor 0.05, neighbours 1 (max 3),
maxMergedChunks 5, includeBibliography false, includePublisherMatter false (contents and index never), relevance off
(when on: maxCandidates `max(20, limit)`, minKept 0, vendor typesafe). Invalid values are 400: an unknown scope `kind` is
`SCOPE_INVALID`, an unknown `mode` `RETRIEVAL_SETTINGS_INVALID`. `GET /api/search/defaults` returns the effective values
(`perBookMin`, `perBookMax`, `maxCandidates` derived from the limit as above; nothing is null), and every result carries
the effective settings it ran with.

## Stub vendor

The stub reranker keeps the order it is given (the first passage scores highest), so the stub profile and the e2e stack rank as the
unreranked pool does; a test scripts other scores with a `StubReranker` bean ([../model/stub-vendor.md](../model/stub-vendor.md)).

`PassageRelevanceStubDecider`: probability = 0.10 + 0.85 x the share of the question's words of 4 or more letters found
in the passage. Deterministic, used by tests and e2e.

## Timings

Measured by `ScopedSearchTimingIT` (`.\gradlew.bat timingTest --tests "*ScopedSearchTimingIT"`, not part of `check`);
results per scope kind are in [passage-search.md](passage-search.md#timings-per-scope-kind).
