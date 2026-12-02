# Question flow overview: from a question to cited passages

One page that follows a question from the composer to a streamed, cited answer and the page it opens: the steps in order,
the algorithm of each, which model is called and what is stored, with measured cost and time. The index it reads is
described in [../processing/indexing-overview.md](../processing/indexing-overview.md). Each step's topic file owns its
details and limits; this page links to them and does not replace them.

## Data flow

```
POST /api/conversations/{id}/messages {text, intent?}  (server-sent events)
 │
 ├─ 1 start (request thread, one transaction): validate, lock the conversation, merge settings,
 │        resolve the scope NOW, store the question + an empty STREAMING answer with its snapshot
 ├─ 2 route      (intent Auto only)        TypeSafe decision answer/route-intent
 ├─ 3 condense   (follow-ups only)         Anthropic answer/condense-question → standalone query
 ├─ 4 retrieve                             Voyage query embedding
 │        hybrid search: vector leg (HNSW or exact) + full-text leg → candidate pool (40 + 20, by cosine)
 │        diversify per book → relevance filter (TypeSafe answer/passage-relevance)
 │        neighbour expansion → citation data
 ├─ 5 label passages P1…Pn, store them (message_passage), event `passages`
 ├─ 6 generate   prompt of the intent, streamed → events `delta`
 ├─ 7 read the text: markers [Pn], <gk> spans, sentences
 │   strict mode: claim check (TypeSafe answer/claim-support) → repair (Anthropic) → check again
 └─ 8 build citations (span, pages, highlight), complete in one transaction → events `citation`…, `done`
        │
        └─ reader link → GET /api/books/{id}/file (Range) + /highlight → the page with the span marked
```

No database transaction is open while a model is called. All calls of one answer share a trace id and the answer's
message id in `llm_call`. The flow and its failure rules are in
[answering-and-grounding.md](answering-and-grounding.md).

## Steps

| Step | How it works | Details |
|---|---|---|
| 1 Start | Strips the question (at most 20,000 characters), refuses a second answer while one is streaming (409), merges the conversation's settings with the question's override and resolves the scope at that moment. A scope is the library, a collection, selected books, one book or one section; books that cannot be used are listed with a reason (indexing, no text layer, not embedded in the active space), never dropped silently. Everything that can be refused is refused here, before a stream opens. | [scopes.md](../retrieval/scopes.md), [model.md](model.md) |
| 2 Route | Only for Auto: one choice decision picks the intent (answer, explain, summarize, translate-and-explain, apply, research, compare) among those the scope allows; accepted at 0.6. | [intents.md](intents.md) |
| 3 Condense | The first question of a path is searched as typed. A follow-up gets one low-effort call that turns the earlier turns and the question into a standalone query of one line (at most 500 characters); a failure falls back to the typed question. | [answering-and-grounding.md](answering-and-grounding.md) |
| 4 Retrieve | Embeds the query in the active space (cut at 2,000 characters). Vector leg: exact scan for a scope of up to 3,000 chunks or a section; otherwise the space's HNSW index with the books as an index condition (iterative scan, `ef_search` 200–1,000). Full-text leg: at most 32 distinct words, `simple` configuration without accents, `ts_rank_cd`. Pool: the best 40 of the vector leg and the best 20 of the full-text leg, each once, ordered by cosine similarity to the query (the reranker then orders it). Selection in multi-book scopes guarantees the best evidence passages of every book a place (a passage is evidence at 0.05 of the best cosine similarity of the pool; books without evidence are named, not padded). The relevance filter (on in strict mode) asks a yes-no decision per passage (accepted at 0.6). Each hit is widened by one neighbouring chunk of the same section. Bibliography, publisher matter, contents and index are left out by default. Defaults: 10 passages from 60 candidates. | [passage-retrieval.md](../retrieval/passage-retrieval.md), [passage-search.md](../retrieval/passage-search.md) |
| 5 Label | Passages become `P1`…`Pn` in retrieval order and are stored with the answer, so the answer can be re-read and cited later exactly as it was written. | [answering-and-grounding.md](answering-and-grounding.md) |
| 6 Generate | The intent's prompt gets the question as typed, the earlier turns, the labelled passages, the grounding block and the language of the question; the answer streams as deltas. Strict mode with no passage left makes no call and says the sources hold nothing on it. A summary reads the stored section and book summaries instead of a search; a research lets the model call search tools (up to 8 rounds, 24 calls); a comparison retrieves up to 5 passages per author (at most 6 authors) and returns a structured result. | [intents.md](intents.md), [comparison.md](comparison.md) |
| 7 Check | The text is read in one pass: `[Pn]` markers, `<gk>` general-knowledge spans, sentences. Grounding mode decides the rest: strict (every substantive sentence cites a passage, `<gk>` removed, claim check on), library-first and general (`<gk>` kept, no check; sentences that name no source are listed without a model call). The strict claim check asks per sentence whether it is cited and whether the passage supports it; flagged sentences go to one repair call and are checked again. | [answering-and-grounding.md](answering-and-grounding.md) |
| 8 Cite | Each marker becomes a citation: the book, edition, chapter and heading path, printed and PDF page, the supporting span narrowed inside the passage, the excerpt the book's excerpt policy allows, gaps that are named rather than invented (no printed page, no edition…), and highlight rectangles from the glyph positions of the page. The citation keeps an anchor of its text, so it is relocated when the text of the book is extracted again. The answer is completed in one transaction. | [citations.md](citations.md), [../processing/highlight.md](../processing/highlight.md) |
| Reader | The citation's link opens the reader at the page; the PDF is streamed from the large object by byte range and the span is drawn from the stored rectangles. | [../catalog/file-streaming.md](../catalog/file-streaming.md) |

Stopping an answer closes the stream: the generation call is cancelled at the vendor, logged `CANCELLED`, and the answer is
stored as `CANCELLED` with its partial text.

## What is stored per answer

`message` (the question and the answer, with a snapshot of settings, scope, search query and the report), `message_passage`
(the labelled passages), `citation` (one row per marker with span, pages, excerpt and highlight), and one `llm_call` row
per model call. A stored answer is final; regenerating creates a sibling answer.

## Measured cost and time (real library, 2026-12-01)

Averages over the answers of the live checks, from `llm_call`:

| Call | Vendor | Input tokens | Output tokens | Seconds |
|---|---|---|---|---|
| query embedding | Voyage | 13 | — | 1.0 |
| passage relevance (strict) | TypeSafe | 10,400 | 340 | 0.6 |
| answer generation (streamed) | Anthropic | 10,000 | 1,200 | 8.6 |
| claim check (strict) | TypeSafe | 18,200 | 1,240 | 0.5 |
| repair (when flagged) | Anthropic | 9,200 | 1,200 | 5.9 |
| intent routing (Auto) | TypeSafe | 670 | 70 | 0.4 |
| condensing (follow-up) | Anthropic | 1,000 | 40 | 0.8 |

A strict answer is therefore 3–6 calls: about 20–40k input tokens and 10–25 seconds, most of it the streamed generation.
Library-first and general answers skip the relevance filter
and the claim check: about 2 calls and 10k input tokens. Search itself is fast: the vector leg over 10 books (15,000
chunks) takes about 43 ms, a full-text search over the library about 100 ms, and a search over 450,000 chunks stays within
the bound of `PassageSearchTimingIT` ([passage-search.md](../retrieval/passage-search.md)).
