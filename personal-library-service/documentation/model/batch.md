# Vendor batches

Deferred model work through the vendors' batch APIs, kept as durable state in PostgreSQL: how a stage submits requests,
how the batch is followed until the vendor ends it, how results are stored, and why a paid batch is never lost. Module
`model`; the stage side (modes, suspension, applying results) is in
[../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md).

## Code locations

- Public (`model/`): `BatchGateway` (the whole contract, with its records `Owner`, `Work`, `Item`, `Settled`, `Progress`),
  `StubBatchControl` (test switches of the stub vendor), `ModelProperties.Batch` and `ModelProperties.Stub`.
- `model/internal/`: `BatchService` (implements `BatchGateway`: submit, split, poll, settle, reconcile, abandon),
  `BatchStore` (all SQL of the two tables), `BatchPoller` (the thread), `BatchVendors` (adapters by vendor key),
  `BatchVendor` (the adapter SPI) with `AnthropicBatchVendor`, `FileBatchVendor` (OpenAI and Voyage), `StubBatchVendor`;
  `BatchHttp` (HTTP and error translation).
- Tables `model_batch`, `model_batch_item` (`V113_1__model_batches.sql`); the call rows are `llm_call` rows of mode `BATCH`.
- Tests: `BatchVendorWireTest` (wire formats against a local server), `BatchIndexingIT`, `BatchLifecycleIT` (processing
  package: the whole lifecycle with the stub vendor), `LlmCallLogIT` (call rows), live `BatchLiveTest`.

## What can be batched

| Work | Batched | Vendor API |
|---|---|---|
| Generation prompts (`GenerationWork`), for example the table-of-contents parse | yes | Anthropic Message Batches; OpenAI Batch API on `/v1/chat/completions` |
| Embeddings (`EmbeddingWork`) | yes | OpenAI Batch API on `/v1/embeddings`; Voyage batch inference on `/v1/embeddings` |
| Classification decisions | never | neither TypeSafe (no batch API) nor the OpenAI Decisions API offers one; decisions stay online in both indexing modes |
| Streaming, tools, requests with attachments | never | a batch request is one request and one answer |

`BatchGateway.supports(work)` says whether a request can go to a vendor batch now: the vendor of the resolved model has a
batch adapter and a key (the stub vendor always has one). A stage that gets `false` does that work online.

## Vendor facts the adapters rely on

Checked against the vendors' public documentation when the adapters were written:

- **Anthropic** (platform.claude.com/docs/en/build-with-claude/batch-processing): `POST /v1/messages/batches` with
  `requests: [{custom_id, params}]`, `params` are those of `/v1/messages` (structured output as
  `output_config.format`, effort as `output_config.effort`); up to 100,000 requests or 256 MB per batch; most batches finish
  within an hour, at the latest in 24 hours, then the unfinished requests are `expired`; `processing_status`
  `in_progress` / `canceling` / `ended`; results at `GET .../{id}/results` as JSON lines (`succeeded`, `errored`, `canceled`,
  `expired`) in any order; results are kept 29 days; 50 % cheaper. `custom_id` is `[A-Za-z0-9_-]{1,64}`. A batch has no
  metadata and no way to read its requests before it ends.
- **OpenAI** (developers.openai.com/api/docs/guides/batch): `POST /v1/files` (`purpose=batch`, JSONL of `{custom_id,
  method, url, body}`, one model per file), then `POST /v1/batches` (`input_file_id`, `endpoint`, `completion_window`
  `24h`, `metadata`); up to 50,000 requests, 200 MB, 50,000 embedding inputs per batch; statuses `validating`, `in_progress`,
  `finalizing`, `completed`, `expired`, `cancelling`, `cancelled`, `failed`; results in `output_file_id`, failures (and
  `batch_expired` requests) in `error_file_id`, any order; 50 % cheaper; `/v1/decisions` is not a batch endpoint.
- **Voyage** (docs.voyageai.com/docs/batch-inference, public preview): the same file/batch endpoints on
  `https://api.voyageai.com`, lines `{custom_id, body}` (no method or url), the model and `input_type` once in the batch's
  `request_params`, window `12h`, up to 100,000 inputs per batch, at most 100 batches in flight per organisation; 33 %
  cheaper; unfinished requests are in the error file as `batch_expired`.
- **TypeSafe (Jev)** has no batch API; its decisions are online.

## Model

`model_batch` is one vendor batch: vendor, kind (`GENERATION` or `EMBEDDING`), model, the owner (`book_id` and `stage`),
the trace id, the vendor's batch id, request count and bytes, `prepared_at`, `submitted_at`, `expires_at`, the poll
schedule (`next_poll_at`, `poll_count`, `poll_error`), progress (`done_count`, `failed_count`), `settled_at` and
`consumed_at`. `model_batch_item` is one request: `custom_id` (the batch id, `_`, a sequence number: this is what the
vendor echoes), `work_key` (the stage's own correlation id), `refs` (for embeddings the `chunk:<id>` of every text),
the output schema, the status, the error and the result until it is consumed.

Batch status: `PREPARED` (intent stored, vendor not confirmed) → `SUBMITTED` (the vendor holds it) → `COMPLETED` (the vendor
ended it and every result is stored; requests may be expired or failed individually), or `FAILED` (refused, or unknown to
the vendor afterwards), `CANCELLED` (given up by the owner's switch to synchronous indexing), `LOST` (never found at the
vendor). **Unsettled** means `PREPARED` or `SUBMITTED`. A settled batch is **consumed** once by its stage.

Item status: `PENDING`, `SUCCEEDED`, `INVALID` (the model answered but not in the shape of the output schema; the answer is
kept with its finish reason so the stage can decide, for example split a contents window that was cut off), `ERRORED`,
`EXPIRED`, `CANCELED`. `Item.answered()` is true for the first two.

## Flow

1. **Prepare.** `BatchService.submit` renders every request exactly as an online call would be (prompt, resolved model,
   capabilities, parameters: `DefaultGenerationGateway.prepare`) and groups requests by vendor, kind and model.
2. **Split.** A group is cut into batches within the adapter's `Limits` (requests, bytes, inputs). A request that alone exceeds
   a limit goes alone and the vendor refuses it.
3. **Intent.** One transaction stores the `PREPARED` batch and its items; then one `llm_call` row per request with status
   `SUBMITTED`, mode `BATCH`, the batch id and the custom id. Only then is the vendor called.
4. **Submit.** A vendor refusal (`VENDOR_AUTH_FAILED`, `MODEL_REQUEST_REJECTED`, `VENDOR_RATE_LIMITED`) marks the batch `FAILED`
   at once and is thrown. Any other failure (a timeout, a 5xx, a lost answer) leaves it `PREPARED`: the vendor may hold it.
   On success the batch is `SUBMITTED` with the vendor's id and expiry.
5. **Poll.** The poller asks every batch whose `next_poll_at` has passed. The pause grows by half each time from `min-poll` to
   `max-poll`; a failed check records `poll_error` (visible to the owner) and backs off the same way. `FOR UPDATE SKIP LOCKED`
   reserves a batch, so two processes never poll the same one.
6. **Settle.** When the vendor says the batch ended, its results are read, matched to the items **by custom id, never by
   position**, stored, and the call rows are closed (`SUCCEEDED`, `ERROR` with the vendor's reason, `CANCELLED`) with the
   token usage of the batch result. The call rows are closed before the batch row commits, so a crash in between repeats the
   step. Requests the vendor returned nothing for become `EXPIRED`. A generation answer that violates the output schema is
   `INVALID`. A batch still running one `expiry-grace` after its expiry is cancelled and settled as expired.
7. **Consume.** The stage reads `settled(book, stage)`, applies the items, then calls `consume`, which sets `consumed_at` and
   clears the stored payloads (vectors are not kept in the database twice).

## Never losing a paid batch

- The intent (step 3) is committed before the vendor sees the request, and its id is the **marker**: the custom ids start
  with it, and for OpenAI and Voyage it is also in the batch `metadata` (`pl_batch`).
- A `PREPARED` batch older than `prepared-grace` is **reconciled** by the poller: the vendor's batches created since the
  intent are listed; OpenAI and Voyage return the one whose metadata holds the marker; for Anthropic (no metadata) the
  candidates that have ended are recognised by the custom ids in their results, running ones are waited for. A match is
  adopted (`SUBMITTED`) and followed like any other. No match is `LOST` when no unexplained candidate is still running and
  twice the grace has passed, or at the latest at `reconcile-horizon` (26 h, past the longest vendor window); its requests
  are then asked again.
- A stage never submits while an unsettled batch of the same book and stage exists, so a crashed or retried execution does not
  pay twice for work that is in flight.
- Everything is in tables: a restart or a recreation of the containers continues from the rows (`next_poll_at` is a timestamp,
  nothing is held in memory). The stub vendor keeps its batches in memory, so a batch it no longer knows ends `FAILED` and is
  asked again.

## Partial results and rules for retrying

A request that errored, expired or was cancelled has no answer. The stage asks for what is missing again in a new batch, up to
`personal-library.processing.batch-max-rounds` (3) submits per run of the stage; after that the stage does the rest with
online calls. Requests that were answered are never asked again.

## Switching to synchronous indexing

`abandon(book, stage)` first looks at each submitted batch: if the vendor has ended it meanwhile the results are stored for the
stage to use; otherwise the batch is cancelled at the vendor (best effort) and closed (`CANCELLED`, call rows `CANCELLED`). A
request the vendor had already processed when the cancel arrived is billed but unused: the window is small because the batch
is checked first.

## Rules

- A request MUST be matched to its result by custom id or work key, never by position. Reason: every vendor returns results in
  any order.
- A batch row MUST be committed before the vendor is called. Reason: that is what makes a lost answer recoverable.
- A stage MUST NOT put classification decisions in a batch; `BatchGateway` takes generation prompts and embeddings only.
  Reason: no decision vendor has a batch API, and decisions are cheap and fast.
- The vendor key MUST go only to the vendor's own host (`BatchHttp` sets it as a fixed header of one base URL).

## Settings

`personal-library.models.batch.*` (`ModelProperties.Batch`): `poller-enabled` (true), `poll-interval` (5 s), `min-poll` (30 s),
`max-poll` (10 min), `prepared-grace` (2 min), `reconcile-horizon` (26 h), `expiry-grace` (1 h), `anthropic-version`
(`2023-06-01`). Stub: `personal-library.models.stub.batch-latency`, `batch-polls`, `batch-max-requests`
([stub-vendor.md](stub-vendor.md)). Vendor base URLs and keys: `personal-library.vendors.<vendor>.*`.

## How to add a batch vendor

1. Implement `BatchVendor` (wire format only) and register it in `BatchVendors` for the vendor key, with the key check.
2. Return honest `Limits`; make `submit` put the marker into the custom ids and, if the vendor can, into metadata, and make
   `find` return the batches that carry it (`attributed`) or `carries` answer for a batch that has ended.
3. Add a wire test against `MockVendorServer` and a `live`-tagged case in `BatchLiveTest`.
