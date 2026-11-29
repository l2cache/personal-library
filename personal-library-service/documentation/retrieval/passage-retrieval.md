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
- `retrieval/internal`: `DefaultPassageRetriever`, `Diversifier`, `NeighbourExpander`, `PassageText`, `RelevanceFilter`,
  `PassageRelevanceStubDecider`. Decision file `prompts/answer/passage-relevance.md`.
- `retrieval/web/SearchController`: `POST /api/search/passages`, `GET /api/search/defaults`.
- Tests: `PassageRetrieverIT`, `PassageEvidenceIT` (ranking, floor, publisher matter, containment, generation change),
  `RelevanceHonestyIT`, `LargeScopeIT` (3,000 books), `SearchApiIT`, `DiversifierTest`, `PassageTextTest`, `RrfFusionTest`;
  `ScopedSearchTimingIT` (tag `timing`), `PassageSearchLiveTest` (tag `live`).

## Pipeline

1. Resolve the scope (unusable: outcome `SCOPE_UNUSABLE`, no model call).
2. Embed the query as a QUERY (logged in `llm_call` with the trace id); skipped for FULL_TEXT mode. A query over 2,000
   characters is cut (note `QUERY_TRUNCATED`); over 20,000 is refused (400). Any text is safe: it is never interpreted as
   query syntax.
3. Hybrid retrieval in the active space (`PassageSearch` legs, weighted reciprocal rank fusion) into a pool of
   `candidates`.
4. Selection in multi-book scopes (`Diversifier`). **The final list is in score order and its rank is the position**;
   diversification decides only WHICH passages are in. Round r (r below `perBookMin`) guarantees the r-th best
   *evidence* passage of every book a place; the remaining places go to the best passages of the pool, at most
   `perBookMax` per book. A passage is **evidence** when its fused score is at least `perBookFloor` (default 0.3, a
   `RetrievalSettings` field, 0 to 1) times the best fused score of the pool (HYBRID mode; in the single-leg modes
   membership of the pool is the evidence, since those scores say nothing about a ratio). With reciprocal rank fusion
   (k 60) 0.3 means a passage found by one leg only qualifies up to about rank 41, one found by both legs deeper. A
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

`rewriteQuery` (default true) is read by conversations, not by the retriever: with false a follow-up is searched as typed
instead of being condensed into a standalone query ([../conversation/answering-and-grounding.md](../conversation/answering-and-grounding.md)).

Defaults: mode HYBRID, limit 10 (max 50), candidates 60 (max 200), vectorWeight 1, textWeight 1, rrfK 60, diversify
true, perBookMin `min(2, limit)`, perBookMax half the limit rounded up, perBookFloor 0.3, neighbours 1 (max 3),
maxMergedChunks 5, includeBibliography false, includePublisherMatter false (contents and index never), relevance off
(when on: maxCandidates `max(20, limit)`, minKept 0, vendor typesafe). Invalid values are 400: an unknown scope `kind` is
`SCOPE_INVALID`, an unknown `mode` `RETRIEVAL_SETTINGS_INVALID`. `GET /api/search/defaults` returns the effective values
(`perBookMin`, `perBookMax`, `maxCandidates` derived from the limit as above; nothing is null), and every result carries
the effective settings it ran with.

## Stub vendor

`PassageRelevanceStubDecider`: probability = 0.10 + 0.85 x the share of the question's words of 4 or more letters found
in the passage. Deterministic, used by tests and e2e.

## Timings

Measured by `ScopedSearchTimingIT` (`.\gradlew.bat timingTest --tests "*ScopedSearchTimingIT"`, not part of `check`);
results per scope kind are in [passage-search.md](passage-search.md#timings-per-scope-kind).
