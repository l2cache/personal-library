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
- `processing/internal/EmbeddingSwitch` (the switch and its view), `processing/web/EmbeddingSpacesController`,
  `processing.SpaceBackfill` (the port parts such as the concepts implement; `knowledge/internal/ConceptBackfill`).
- Tables `embedding_space`, `chunk_embedding`, `book_embedding_state`, `book_question_readiness` (`V112_1`; `V122_1` allows 2 to 4,000 dimensions; `V121_1` adds
  the status BACKFILLING and `backfill_started_at`, `activated_at`, `backfill_problem`).
- Tests: `EmbeddingSpaceDeleteIT`, `SyncIndexingIT`, `EmbeddingPlannerTest`, `PassageSearchIT`, `PassageSearchTimingIT`.

## Embedding space

A space is **vendor + model + dimensions** (`EmbeddingSpace.key` is `vendor/model`, for example `voyage/voyage-4`). Rules:

- Vectors of different spaces never mix: every vector row carries its `space_id`, every query names one space, every
  index is restricted to one space.
- The **active** space is the one questions are answered from and new text is embedded in; exactly one is (a unique
  partial index enforces it). It is what the owner chose last ([Switching](#switching-the-space)); the configured embedding
  model (`personal-library.models.embeddings`) only fills the first registration of a new installation. The exception is
  a space whose model can no longer be called as itself (its vendor lost its key: the call would be answered by a
  substitute of another size): `EmbeddingSpaces.active()` then registers the configured model after substitution
  (`voyage/voyage-4` becomes `openai/text-embedding-3-small`; the stub profile files its hashed vectors under the stub's own
  space) and makes it active at once, so the vectors are filed under the model that made them. That takeover needs no
  owner action and re-embeds the library with the substitute's vendor: it is logged at WARN, stored as
  `embedding_space.fell_back_from` on the new active space (cleared by the next owner switch) and shown by
  `GET /api/embedding-spaces` (`fellBackFrom`). When no model can be resolved at all (no key of the configured model or of its
  substitute) the stored active space stays active and the overview shows it as not callable with `problem`. A space keeps its vectors
  when another becomes active; switching back costs nothing for what it holds. A space cannot change its size: the same
  key with another `dimensions` is an error, give the model another catalog name.
- **Spaces coexist.** A book can be embedded in several spaces; `EMBED` embeds into the active space (and the one being filled while a switch runs) and is
  `outdated` (queued again at the next `JobEngine.enqueue`, that is at the next start or upload) when the book lacks
  vectors there. That is the "additional indexing" of the library for a second vendor.

### Column type and index per space

`chunk_embedding.embedding` is an unconstrained `vector` (a column cannot have a size per row). A space's size is applied
by an expression: `(embedding::vector(1024))`. `EmbeddingSpaces` creates, when it registers a space:

```sql
CREATE INDEX chunk_embedding_hnsw_<id> ON chunk_embedding USING hnsw ((embedding::vector(<N>)) vector_cosine_ops)
    WHERE space_id = <id>
```

Above 2,000 dimensions (pgvector's HNSW limit on `vector`), for example `openai/text-embedding-3-large` (3,072), the
index and every distance on `chunk_embedding` use `halfvec` instead: `((embedding::halfvec(<N>)) halfvec_cosine_ops)`
and `CAST(:q AS halfvec(<N>))`, up to 4,000 dimensions (`EmbeddingSpaces.MAX_DIMENSIONS`, the table check since
`V122_1`; `EmbeddingSpaces.indexType`, `sqlType` and `vectorExpression` choose the type, and `JdbcPassageSearch`
uses them). The stored column stays 32-bit `vector`; only the index and the compared values are 16-bit, which for
normalised embeddings changes the cosine distance by about 1e-3, far below the gap that orders passages (this is the
vendor-neutral expectation, not measured here; the exact scan of a small scope uses the same halfvec expression, so both
paths rank alike). Distances on concepts, tags and the overlap stage have no index and stay `vector(N)`. A model
above 4,000 dimensions is not a space: the catalog view marks it `callable: false` with an `unavailableReason`, and
`activate` answers 400 `EMBEDDING_SPACE_TOO_LARGE`; any other database refusal while registering a space answers 400
`EMBEDDING_SPACE_INVALID`, never 500.

A partial index: each space has its own graph, and a query that restricts `space_id` uses exactly that index. The
space id is written into the statement as a literal because a generic plan cannot match a parameter against a partial
index. The index is created at registration and not by Flyway, because spaces are configuration,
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
chunked book's counts are recalculated before its jobs are queued: a book with no vectors in the active space (it fell back to
another model because its key is gone) loses its "ready" mark at once and `EMBED` (outdated) is queued for it, so the card says
pending until the additional indexing is done. A book that has a chunk set with no chunk (only contents and index
sections, or blank text) is `book_question_readiness.empty = true`: the API says `questions.empty` (`indexing`:
`nothingToIndex`), and the badge shows "Catalogued - nothing to index" instead of waiting forever. No embedding request is made for a chunk
that has a vector in the space, which is the **content-hash memo**: unchanged text keeps its chunk id (see
[chunking.md](chunking.md)) and so its vector.

## Switching the space

The owner switches in Settings (`GET /api/embedding-spaces`, `POST /api/embedding-spaces/{vendor}/{model}/activate`,
`POST /api/embedding-spaces/backfill/cancel`, `DELETE /api/embedding-spaces/{vendor}/{model}`, `GET /api/embedding-spaces/{vendor}/{model}/holdings`; the key `vendor/model` is two path segments). A space has the status
`ACTIVE` (one), `BACKFILLING` (at most one), `INACTIVE` (keeps its vectors); the overview also lists the embedding models
of the catalog that have no space yet as `AVAILABLE`. The recipe, `EmbeddingSwitch`:

1. **Activate** a callable space (`EMBEDDING_SPACE_UNAVAILABLE` 409 when its key is missing: a substitute would file other
   vectors under its name; `EMBEDDING_SPACE_UNKNOWN` 404 when it is not an embedding model of the catalog, the stub models
   only under the stub profile): the space is registered (its partial HNSW index is created), set `BACKFILLING`, and every
   book that is not ready there gets its stages queued again (`JobEngine.enqueue`: `EMBED` is outdated). Activating the
   active space ends a switch under way; activating another space while one fills replaces it (the first keeps its vectors).
2. **Backfill**: `EMBED` embeds a book into the active and the filling space, in the book's own indexing mode (online or a
   vendor batch), so a book uploaded meanwhile is complete in both. Retrieval, the readiness cards show, query embedding
   and all new questions stay on the active space (`EmbeddingSpaces.active()`); the filling space is searched by nobody.
   Storing vectors of the filling space only updates that space's counts: `EmbeddingStates.refresh` publishes the catalog
   readiness (question and discovery readiness) for the ACTIVE space, read inside the same transaction, so a book half
   embedded in the filling space, or a job that waits for the vendor, never loses its readiness.
3. **Concepts**: when every book with chunks is ready in the filling space, each `SpaceBackfill` part embeds one batch of
   what it lacks there per call of `EmbeddingSwitch.advance` (`ConceptBackfill`: 64 concepts whose vector of "name -
   description" is missing or was made from another text; the vectors concept linking compares). A request thread (`activate`)
   never embeds: it registers the space, queues the books and returns; the batches run in the worker threads. A failure is
   recorded as `backfill_problem` and retried on the next call; tag vectors are made on use as before.
4. **Swap**: when all parts are complete (checked in the same call as the last batch), one transaction under the
   registration lock makes the filling space `ACTIVE` and the old one `INACTIVE` (it refuses when the space is no longer
   BACKFILLING, for example because the switch was ended meanwhile) and tells the catalog the readiness in the new active space (`book_question_readiness`, cards, `questions` of a book).
   Nothing is deleted: the old space keeps vectors and index, so switching back needs only what was added since, and a space
   that holds every vector swaps at once.

A switch only fills the new space. `EMBED` that fills it ends `supplementary` and is `outdated` without invalidating its
dependents ([pipeline-and-jobs.md](pipeline-and-jobs.md)), so neither the fill nor the swap runs `CLASSIFY`, the knowledge
stages or `OVERLAP` again, and no model call but embeddings is made; after the swap `CLASSIFY` tag relevance makes the
new space's tag vectors on use. Reprocessing a book (new chunks) still queues its dependents.

`EmbeddingStates.activeSpace` reads the ACTIVE row `FOR SHARE`, so the swap's `UPDATE` waits for store transactions in
flight (a store takes its job row, then this row; the swap takes the advisory lock, then this row: no cycle); a read that
waited across a swap repeats and sees the new active space.

`activate` and `cancel` wait at most 1.5 s for the switch's lock (a worker may hold it while it embeds a batch of concepts)
and otherwise answer 409 `EMBEDDING_SWITCH_BUSY` ("try again in a moment"), which the Settings panel shows.

The switch advances after every `EMBED` job (`JobEngine.onEmbedJob`), when a worker is idle (every 30 s it also queues the
books that still lack vectors, `onIdle`) and at startup. It is only ever started by the owner's `activate`; a deploy, a
restart or an upload never starts one and a restart with nothing changed makes no embedding request. A book whose `EMBED` fails
holds the switch (`booksFailed`, `failedBookIds`: a failed `EMBED` job is not queued again by the switch, retry the book from its page); a book not yet chunked when the swap happens is embedded in the new
active space only (the old one gets it at a switch back). A concept created while the switch runs has its vector in the active
space only; the linking stage tops up the space it then finds missing.

`GET /api/embedding-spaces` shows per space the status, whether it `callable`, `booksReady` / `booksTotal` and, for the filling
space, `backfill`: books ready and failed, chunk vectors embedded of all chunks, `tokensToEmbed` (estimated tokens of the chunks
still lacking a vector), `tokensSpent` (input tokens of the embedding calls to that model since the switch began), the progress
of each part (`concepts`) and `problem`; `costNote` says what a switch costs. The per-book view is
`GET /api/books/{id}/indexing` (each space with its counts and readiness).

## Deleting a space

`DELETE /api/embedding-spaces/{vendor}/{model}` frees the storage of a model the owner no longer wants
(`EmbeddingSwitch.delete`, `EmbeddingSpaces.deleteVectors`). It deletes the per-book states, the HNSW index and the chunk,
concept and tag vectors of an `INACTIVE` space, including one left partly filled by a cancelled switch, and answers what
was deleted plus the new overview. Refused: the ACTIVE space (409 `EMBEDDING_SPACE_ACTIVE`), the BACKFILLING one (409
`EMBEDDING_SPACE_BACKFILLING`, cancel the switch first), a space never registered (404 `EMBEDDING_SPACE_UNKNOWN`), 409
`EMBEDDING_SWITCH_BUSY` while the switch's lock is held and 409 `EMBEDDING_SPACE_DELETE_BUSY` when the index cannot be
dropped within 30 s (a long transaction uses the table).

- **The `embedding_space` row stays.** `book_overlap` rows computed while the space was active refer to it by foreign key,
  and those results belong to the owner and outlive their vectors. A deleted space is an INACTIVE space that holds
  nothing; the UI offers no delete for it. Activating it again queues every book and embeds from scratch;
  `EmbeddingSpaces.register` (the activate path) re-creates the missing index and `createIndex` rebuilds one left invalid. The end of a deletion and the takeover of `active()` also call `reconcileStates`, because a store running meanwhile may have written a state row.
- **Order.** The states go first, then the index, then the vectors. A state that outlived its vectors would claim a book
  ready and a switch would publish an empty space; vectors without a state are harmless. As a second line of defence
  `register` calls `reconcileStates`, which recounts the vectors of every state of the space and drops `ready_at` where they
  differ, so an interrupted deletion, or vectors removed by hand, make the next activate re-embed.
- **Locking.** `EmbeddingSwitch.delete` holds the switch's lock for the whole deletion (an activate or swap waits or answers
  `EMBEDDING_SWITCH_BUSY`). Every batch transaction takes the advisory lock of the registration
  (`pg_advisory_xact_lock(hashtext('embedding_space'))`) and the space's row `FOR UPDATE` and re-checks INACTIVE. The
  takeover of `EmbeddingSpaces.active()` and `register` refuse a space that is being deleted (409
  `EMBEDDING_SPACE_BEING_DELETED`, an in-memory set under the registration lock, so it assumes a single service process). `EmbedStage.store` reads the space's row
  `FOR SHARE` and stores nothing in a space that is neither ACTIVE nor BACKFILLING, so a fill job that outlives a cancelled
  switch cannot refill a deleted space.
- **No long locks.** The index is dropped with `DROP INDEX CONCURRENTLY` outside a transaction (it blocks neither reads nor
  writes; `lock_timeout` 30 s), then the rows go in batches of 5,000 rows per transaction. The active space has its own
  partial index and rows, so its searches and writes are not affected. An interrupted deletion leaves an INACTIVE space; repeat
  the delete or activate it.
- **What is shown.** The overview marks an INACTIVE space `holdsVectors` (three key lookups, cheap enough for the 3-second
  poll). `GET /api/embedding-spaces/{vendor}/{model}/holdings` counts exactly: `chunkVectors`, `conceptVectors`,
  `tagVectors` and `approxBytes` (4 bytes per dimension plus row overhead per vector, plus the size of the index; nothing is
  read); the delete dialog asks for it when it opens.
- The request is synchronous: it answers when everything is deleted.

## Calls and vendors

`EmbeddingGateway` is the only route to a vendor. The adapter for Voyage (`VoyageEmbeddingVendor`) is described in
[../model/vendors-and-substitution.md](../model/vendors-and-substitution.md): `https://api.voyageai.com/v1/embeddings`
only, `input_type` `document` for chunks and `query` for questions, `truncation: false`, retries with backoff on 429 and 5xx.
OpenAI `text-embedding-3-small` (1,536 dimensions) is the alternative and the substitute.

## Deploy

Existing books get `CHUNK` and `EMBED` jobs at the next start (`ensureJobs`); nothing re-runs afterwards, and a deploy never switches the space: both stages are
`DONE`, `outdated` is false while the settings and the active space are unchanged. A restart with nothing changed makes
no embedding request (`SyncIndexingIT.enqueueingAFullyIndexedBookAgainQueuesNothing`).

## Configuration

`personal-library.indexing.*` (`IndexingProperties`): `chunk-target-tokens`, `chunk-max-tokens`, `chunk-min-tokens`,
`overlap-fraction`, `embed-batch-texts`, `embed-batch-tokens`. The embedding model: `personal-library.models.embeddings`
(`voyage` / `voyage-4`), its substitute `personal-library.models.substitutions.voyage`, the catalog entry with `dimensions`.
Voyage: `personal-library.vendors.voyage.{api-key,base-url,max-retries}` (`PL_VOYAGE_API_KEY`).
