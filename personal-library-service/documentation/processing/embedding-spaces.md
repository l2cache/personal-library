# Embedding spaces and the passage index

Embeddings of chunks, the embedding space that keeps vectors of different models apart, the per-space HNSW index, the
readiness of a book for questions, and how embedding is structured so that another way of obtaining vectors (a vendor batch) can replace one step. Module
`processing` (with `EmbeddingGateway` of `model` and `PassageSearch` of `retrieval`). Chunks are in
[chunking.md](chunking.md); the vendors are in [../model/vendors-and-substitution.md](../model/vendors-and-substitution.md).

## Code locations

- Public (package `processing`): `EmbeddingSpace`, `EmbeddingSpaces` (`active()`, `find`, `all`), `BookIndex` (what is
  indexed per book and space; `readyForQuestions`, `readyBooks`), `Stage.outdated`.
- `processing/internal/EmbedStage`, `EmbeddingPlanner` (step 1), `VectorProvider` / `SyncVectorProvider` (step 2),
  `EmbedStage.store` (step 3), `EmbeddingStates` (readiness counters).
- `processing/web/IndexingController` - `GET /api/books/{id}/indexing` (chunks, tokens, each space with its counts and
  readiness).
- Tables `embedding_space`, `chunk_embedding`, `book_embedding_state`, `book_question_readiness` (`V112_1`).
- Tests: `SyncIndexingIT`, `EmbeddingPlannerTest`, `PassageSearchIT`, `PassageSearchTimingIT`.

## Embedding space

A space is **vendor + model + dimensions** (`EmbeddingSpace.key` is `vendor/model`, for example `voyage/voyage-4`). Rules:

- Vectors of different spaces never mix: every vector row carries its `space_id`, every query names one space, every
  index is restricted to one space.
- The **active** space is the one the configured default embedding model resolves to **after substitution**
  (`EmbeddingGateway.defaultModel()`): while `PL_VOYAGE_API_KEY` is missing the default `voyage/voyage-4` is replaced by
  `openai/text-embedding-3-small`, so the vectors are filed under the model that made them, and the stub profile files
  its hashed vectors under the stub's own space. `EmbeddingSpaces.active()` registers the space on first use and
  marks it `ACTIVE` (exactly one is; a unique partial index enforces it). A space keeps its vectors when another becomes
  active; switching back costs nothing. A space cannot change its size: the same key with another `dimensions` is an
  error, give the model another catalog name.
- **Spaces coexist.** A book can be embedded in several spaces; `EMBED` embeds into the active space only and is
  `outdated` (queued again at the next `JobEngine.enqueue`, that is at the next start or upload) when the book lacks
  vectors there. That is the "additional indexing" of the library for a second vendor.

### Column type and index per space

`chunk_embedding.embedding` is an unconstrained `vector` (a column cannot have a size per row). A space's size is applied
by an expression: `(embedding::vector(1024))`. `EmbeddingSpaces` creates, when it registers a space:

```sql
CREATE INDEX chunk_embedding_hnsw_<id> ON chunk_embedding USING hnsw ((embedding::vector(<N>)) vector_cosine_ops)
    WHERE space_id = <id>
```

A partial index: each space has its own graph, and a query that restricts `space_id` uses exactly that index. The
space id is written into the statement as a literal because a generic plan cannot match a parameter against a partial
index. (HNSW supports up to 2,000 dimensions on `vector`; the table check enforces it. A space above that needs
`halfvec`, not built here.) The index is created at registration and not by Flyway, because spaces are configuration,
not schema. `chunk_embedding.book_id` repeats the chunk's book so that a scope is a condition of the index scan itself.

Full text: `chunk.tsv` is a generated column `to_tsvector('simple', chunk_unaccent(text))` with a GIN index
(`chunk_unaccent` is an immutable wrapper of `unaccent`): case and accents are ignored, no stemming, any language.

## Readiness

`book_embedding_state(book, space)` holds `embedded_chunks`, `total_chunks` and `ready_at`; a check constraint states the
rule: **`ready_at` is set if and only if every chunk is embedded there and there is at least one chunk**. Counters are
recomputed (`EmbeddingStates.refresh`) in the same transaction that changes chunks or stores a batch, so they cannot
disagree with the rows. The catalog is told about the **active** space through `IndexingProgress.setQuestionReadiness`:
`book_question_readiness` and `book_card.questions_ready_at/questions_space` change in that transaction; the book card,
the book page and `GET /api/books/{id}` show `questions` (null while not ready). A book that is re-chunked loses its
readiness when new chunks lack vectors and gets it back when they are embedded; a search never sees a half-embedded book
(`PassageSearch` only searches books that are ready in the searched space).

## Embedding: plan, obtain, store

`EMBED` is three steps with a seam between each, so a batch route replaces only the middle one:

1. **Plan** (`EmbeddingPlanner`, pure): the chunks without a vector in the space, in order, grouped into requests of at
   most `min(embed-batch-texts, vendor max texts)` texts and `min(embed-batch-tokens, vendor max request tokens)`
   estimated tokens. Voyage `voyage-4`: 1,000 texts and 320,000 tokens per request, 32,000 tokens per text; OpenAI:
   2,048 texts and 300,000 tokens.
2. **Obtain** (`VectorProvider`): `SyncVectorProvider` calls `EmbeddingGateway.embed` with purpose `DOCUMENT` and
   `Call.withReferences("chunk:<id>")`, so the call log names the chunks of every request. In `BATCH` mode the same
   plan goes through `BatchGateway` instead (below).
   In `BATCH` mode (`EmbedStage.toBatchRequests`) every planned request becomes one `EmbeddingWork` (key `embed:<first chunk
   id>`, one `chunk:<id>` reference per text, the space's vendor and model) and `EmbedStage.applyBatchResults` replaces this
   step: it decodes the vectors, drops answers whose space or size no longer fits and stores each request through `store`.
   OpenAI and Voyage have a batch API ([../model/batch.md](../model/batch.md)); a space whose vendor has none runs `EMBED`
   online even in batch mode. A request that failed is asked again, up to `batch-max-rounds`, then done online.
3. **Store** (`EmbedStage.store`): one short fenced transaction per request: inserts the vectors (skipping a chunk that
   was deleted meanwhile and one that is already embedded) and refreshes the counters. A crash after a request loses at
   most that request, and the next run embeds only what is still missing.

`EMBED` fails (and is retried) if a chunk still lacks its vector after the run.

### When the embedding service does not answer

`EmbedStage.obtain` sorts a vendor failure by what the owner can do about it:

- **Key or model wrong** (`VENDOR_AUTH_FAILED`, model not in the catalog): `StageFatalException`, the stage is `FAILED` at
  once with "The embedding service voyage rejected the API key. Fix the key (PL_VOYAGE_API_KEY) and press Retry."; the retry
  button queues it again.
- **Outage, rate limit, timeout** (`VENDOR_RATE_LIMITED`, `MODEL_VENDOR_UNAVAILABLE`, `MODEL_CALL_FAILED`,
  `MODEL_CALL_TIMEOUT`): `StageWaitingException`. The job goes back to `PENDING` without using an attempt; its summary reads
  "Waiting: the embedding service ... is not answering (...)", `processing_job.waiting_since` keeps the first moment, and
  the next try comes after half the time waited (at least `personal-library.processing.waiting-min-delay` 30 s, at most
  `waiting-max-delay` 15 min). After `waiting-horizon` (12 h) the stage fails with the reason and "gave up after waiting".
  The book shows "indexing" meanwhile, and the vectors already stored stay.
- Anything else is an ordinary failed attempt (3 attempts, backoff).

### Readiness and the active space

The readiness a card shows is the one in the **active** space. At startup (`ProcessingStarter.reconcileReadiness`) every
chunked book's counts are recalculated before its jobs are queued: a book with no vectors in the new active space (a key
was added, the model changed) loses its "ready" mark at once and `EMBED` (outdated) is queued for it, so the card says
pending until the additional indexing is done. A book that has a chunk set with no chunk (only contents and index
sections, or blank text) is `book_question_readiness.empty = true`: the API says `questions.empty` (`indexing`:
`nothingToIndex`), and the badge shows "Catalogued - nothing to index" instead of waiting forever. No embedding request is made for a chunk
that has a vector in the space, which is the **content-hash memo**: unchanged text keeps its chunk id (see
[chunking.md](chunking.md)) and so its vector.

## Calls and vendors

`EmbeddingGateway` is the only route to a vendor. The adapter for Voyage (`VoyageEmbeddingVendor`) is described in
[../model/vendors-and-substitution.md](../model/vendors-and-substitution.md): `https://api.voyageai.com/v1/embeddings`
only, `input_type` `document` for chunks and `query` for questions, `truncation: false`, retries with backoff on 429 and 5xx.
OpenAI `text-embedding-3-small` (1,536 dimensions) is the alternative and the substitute.

## Deploy

Existing books get `CHUNK` and `EMBED` jobs at the next start (`ensureJobs`); nothing re-runs afterwards: both stages are
`DONE`, `outdated` is false while the settings and the active space are unchanged. A restart with nothing changed makes
no embedding request (`SyncIndexingIT.enqueueingAFullyIndexedBookAgainQueuesNothing`).

## Configuration

`personal-library.indexing.*` (`IndexingProperties`): `chunk-target-tokens`, `chunk-max-tokens`, `chunk-min-tokens`,
`overlap-fraction`, `embed-batch-texts`, `embed-batch-tokens`. The embedding model: `personal-library.models.embeddings`
(`voyage` / `voyage-4`), its substitute `personal-library.models.substitutions.voyage`, the catalog entry with `dimensions`.
Voyage: `personal-library.vendors.voyage.{api-key,base-url,max-retries}` (`PL_VOYAGE_API_KEY`).
