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
| Classification decisions | never | neither TypeSafe (no batch API) nor the OpenAI Decisions API offers one; decisions stay online in both indexing modes, so a BATCH book's CLASSIFY makes about 4 small online calls (the upload dialog and the processing panel say so) |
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
`consumed_at`. `book_id` references `book(id)` like the book's other tables do. `model_batch_item` is one request: `custom_id` (the batch id, `_`, a sequence number: this is what the
vendor echoes), `work_key` (the stage's own correlation id), `refs` (for embeddings the `chunk:<id>` of every text),
the output schema, the status, the error and the result until it is consumed.

Batch status: `PREPARED` (intent stored, vendor not confirmed) → `SUBMITTED` (the vendor holds it) → `COMPLETED` (the vendor
ended it and every result is stored; requests may be expired or failed individually), or `FAILED` (refused, or unknown to
the vendor afterwards), `CANCELLED` (given up by the owner's switch to synchronous indexing), `CANCEL_PENDING` (given up, but the vendor has not
confirmed that the batch ended: the cancel call failed or the batch still runs; the poller asks again until it ends), `LOST` (never
found at the vendor). **Unsettled** means `PREPARED` or `SUBMITTED`; `CANCEL_PENDING` is neither unsettled nor settled (the
stage does not wait for it, and nothing consumes it until the vendor ends it). A settled batch is **consumed** once by its stage.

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
4. **Submit.** A vendor refusal (`VENDOR_AUTH_FAILED`, `MODEL_REQUEST_REJECTED`, `VENDOR_RATE_LIMITED`, `VENDOR_REDIRECT_REFUSED`) marks the batch `FAILED`
   at once and is thrown. Any other failure (a timeout, a 5xx, a lost answer) leaves it `PREPARED`: the vendor may hold it.
   On success the batch is `SUBMITTED` with the vendor's id and expiry.
5. **Poll.** The poller asks every batch whose `next_poll_at` has passed. The pause grows by half each time from `min-poll` to
   `max-poll`; a failed check records `poll_error` (shown on the book's processing card as "The last status check failed:
   <code>: <message>", cleared by the next successful check) and backs off the same way, with no cap on the number of
   failures while the vendor batch has not expired. Once a `SUBMITTED` batch is past its expiry plus `expiry-grace` and its
   status checks still fail (the vendor never reported the batch ended), it is settled as expired (the last error is in the item
   errors) so the stage goes on or asks the owner. A batch the vendor reported as ended is never settled as expired: when its
   results cannot be collected (download, an unreadable line, a database error) the poll is repeated with the same backoff and the
   card shows "The results of the finished batch could not be collected, trying again: <code>: <message>" until it works. The
vendor ends a batch no later than its expiry, so once the results have stayed unreadable `results-give-up` (3 days) past the
expiry, the batch is settled `FAILED` (code `results_unreadable`, the last error in the item errors) and the stage asks again; without
an expiry the bound is the submit plus 24 hours. A results file over the cap (`BATCH_RESPONSE_TOO_LARGE`) will not get smaller:
the batch fails at once (`results_too_large`) with a message that names `max-result-mb`.
   `BatchStore.claimDue` reserves a batch for five minutes before it is asked, so `next_poll_at` shortly after the last poll with no
   later poll means the process stopped, not that the poller gave up. `FOR UPDATE SKIP LOCKED` reserves a batch, so two
   processes never poll the same one.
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
`personal-library.processing.batch-max-rounds` (3) submits per run of the stage. **A BATCH book never pays online for batchable
work on its own** (work that can be batched; the classification decisions cannot, so they are online by design): when the rounds are used up, or the vendor refuses the batch, the stage stops in the state
`BATCH_INCOMPLETE` and the owner decides (see [../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md)). Requests that were answered are never asked again.

## Giving a batch up

`abandon` runs only on an explicit decision (the owner switches to synchronous indexing, or chooses it for an incomplete
batch), never because a worker lost its lease. For each outstanding batch: a `SUBMITTED` one is asked for its status, cancelled,
and asked again; if the vendor ended it the results are stored for the stage to use (`COMPLETED`, reused and not paid twice),
and when nothing was answered the batch is `CANCELLED`. If the vendor has not confirmed an end (the cancel call failed, or the
batch still winds down) the batch becomes `CANCEL_PENDING` and the poller repeats cancel and status check until the vendor
reports a terminal state; a batch that completed meanwhile keeps its results.

A `PREPARED` batch (the submit answer was lost) is attributed before it is cancelled: OpenAI and Voyage by the marker in the
batch metadata; Anthropic by the custom ids in the results of an ended candidate (`carries`). A running Anthropic batch cannot
be attributed, so for cancelling only (never for adopting) a candidate counts as ours when it has our request count and was
created at most a minute before our intent: a missed cancel keeps billing, and a wrong one is bounded to a batch of that exact
shape created at that moment. A candidate of another size is never cancelled.

`carries` remembers, per batch row, which ended candidates were examined, and reads only the first line of a candidate's
results, so a reconcile cycle does not download them again.

A submit that returns after its row was given up or reconciled to `LOST` (`markSubmitted` finds nothing to update) cancels the
vendor batch it just created through the same mechanism, or follows the row when it already has that vendor id. The poller does
not reconcile a batch whose submit is in flight in this JVM.

## Refusals and missing keys

A 403 or 404 on the upload of an input file or on batch creation is a vendor refusal (`BATCH_NOT_AVAILABLE`): "Voyage did not
accept a batch request (HTTP 403|404). Batch embeddings may not be enabled for this account, or the key is wrong." (Voyage's
batch API is a public preview.) It is not retried; the stage goes to `BATCH_INCOMPLETE` at once. 401 stays `VENDOR_AUTH_FAILED`.

**Paths and redirects.** `BatchHttp` builds every URL as the base URL (trailing slashes removed) plus the vendor's documented
path, with no trailing slash: `POST /v1/files`, `POST /v1/batches`, `GET /v1/batches/{id}`, `GET /v1/batches?limit=..`,
`POST /v1/batches/{id}/cancel`, `GET /v1/files/{id}/content` (OpenAI and Voyage alike); `BatchVendorWireTest` asserts them for
Voyage. A request without a body sends no `Content-Type`. The HTTP client never follows a redirect by itself, because the key
must go only to the vendor's own https host. A redirect answer is the error `VENDOR_REDIRECT_REFUSED` ("<vendor> answered HTTP 307
redirecting to <scheme>://<host>; not followed"; never the path, query or key). Only a file download follows a redirect (at most
three), and only to an https address or the same origin; the key is sent only while every hop stayed on the vendor's origin (a hop
to another origin, and any later hop even back to the vendor, carries no `Authorization` or `x-api-key`). A body is read with a
cap (`max-result-mb`, default 64 MB, far above the few MB a book's batch returns, and never more than an eighth of the JVM's
maximum heap, because the file is parsed after it is read); a larger answer is the error `BATCH_RESPONSE_TOO_LARGE` and is not
read to the end. `VENDOR_REDIRECT_REFUSED` is treated like `MODEL_REQUEST_REJECTED` where
a vendor's refusal is handled (the submit, the stage's `BATCH_INCOMPLETE` decision).

A batch whose vendor has no client any more (the key was removed) is not polled in silence: its poll error says "The key for
<vendor> is missing - batch <id> cannot be collected", and the normal expiry check (expiry plus grace) still ends it.

## What the call log records

Every request of a batch has its own `llm_call` row. `request.vendorRequests` holds the exact per-request vendor payload (the
Anthropic request with `custom_id` and `params`, or the JSONL line) with media redacted and the size cap applied; for
embeddings it holds the usual descriptor instead of the texts. `response.exchanges` holds the vendor's raw result of that request
(the result node, or the JSONL result line).

## Progress on the card

`BatchService` publishes `BatchProgressed(bookId)` when a batch changes; the processing module refreshes the book, which writes
`book_card.batch_submitted_at`, `batch_done` and `batch_requests` (summed over the stages awaiting a batch; cleared when none
waits). The library card API returns them as `batch`.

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
