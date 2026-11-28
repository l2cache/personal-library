# Model call log

Every model call writes one row to `llm_call`; the UI shows them at `/system/llm-calls`.

## Code locations

- `db/migration/V030_1__model_layer.sql` (tables), `V030_2__model_layer_review.sql` (filter indexes, revision activation
  time).
- `model/internal/LlmCallLog` (writes and reads), `LlmCallEntry` (a row under construction).
- `model/LlmCallQueries` - the public read port; `LlmCallSummary`, `LlmCallDetail`, `LlmCallFilter`, `LlmCallPage`.
- `system/web/LlmCallsController` - `GET /api/llm-calls` (filters purpose, prompt, role, vendor, model, book,
  conversation, trace, status, from, to, cursor, limit; newest first) and `GET /api/llm-calls/{id}`.

## What a row holds

Purpose, role, mode (`ONLINE`, `STREAM`, `BATCH`, `DECISION`, `EMBEDDING`), prompt id, prompt version and revision id, requested and effective vendor and model,
`substituted`, status and error text, token counts (input, output, cache read, cache write, reasoning; null when the
vendor does not report them), latency, trace id, parent call id, book / conversation / message ids, batch id and
custom id, and JSON for `parameters`, `request`, `response`, `result` plus the answer text.

- **Every call has a row**, also when it fails before any vendor is reached (prompt not found or invalid, wrong role,
  variable mismatch, render failure, unknown or unavailable vendor, strict mode) in the generation and the embedding
  gateway. The error text starts with the error code (`PROMPT_NOT_FOUND: ...`). Before a prompt or a vendor is known
  the vendor and model columns hold what was requested, or `unknown`.
- **Decisions** write one row per vendor request in the classification gateway, pre-call failures included; what such a
  row holds on top of this is in [classification.md](classification.md).
- **Status**: `SUCCEEDED`, `ERROR`, or `CANCELLED` (the consumer of a stream threw, for example the client went away).
  A stream that ends early, by either cause, keeps the text delivered so far in `response_text` and the tokens the vendor
  had reported.
- `request` is what was sent: for generation the rendered system and user text, the output schema, the tools and the
  attachments; for embeddings every input text. An attachment (an image sent with the user message) is recorded by
  description only, never as bytes or base64: `request.attachments[]` holds `mediaType`, `bytes` (size), `sha256` of the
  content and `source`, a reference to where the bytes come from (for example `book:<id>/COVER`, the book and the image
  kind), so the exact image can be found again and compared by hash.
- `request.vendorRequests[]` is the JSON body of each HTTP request the vendor got, as sent (a tool loop has one per
  vendor request), next to the logical request above. Binary media in it (Anthropic `base64` sources, OpenAI
  `data:...;base64,` URLs) is replaced by `{redacted: "media", mediaType, bytes, sha256, source}`. Headers, and with
  them the API key, are never stored.
- `response` of a generation or embedding row has two parts. `response.exchanges[]` is what the vendor answered, one
  entry per vendor request in order: `status` and `body` as received (JSON when the body is JSON, otherwise text),
  `attemptCount`, and the earlier attempts of a retried request under `retried[]` (each with `attempt`, `status`,
  `body` or `error`). A stream is stored as its raw server-sent-events text with `stream: true`; a stream that is cut
  short keeps what was received. A request that never got a response has `error`. Error rows keep the exchanges of
  the failed call. `response.mapped` is the typed view the application builds from Spring AI's objects: one entry per
  vendor request under `responses` (content blocks including thinking and tool use, ids, model, usage with the native
  usage object), `requests` (their count), `toolInvocations` with their results, `blocks` and `interrupted` for
  streams, and the stop reason. Bodies of non-streamed responses above 16 MiB are cut.
- The stub vendor makes no HTTP request: its exchange is synthetic and marked `stub: true`, with `status` 200 and the
  stub's answer as `body`; `request.vendorRequests[]` holds the stub's input, also marked `stub`.
- For `DECISION` rows `response` is the vendor's HTTP response as received (status and body per attempt, never
  headers), see [classification.md](classification.md).
- `vendor_requested` / `model_requested` are the request after override and role switch, before substitution.
- `vendor` / `model` are what the vendor reported answering (for example a dated model id), so they can differ from the
  catalog name even when nothing was substituted.
- `parameters.ignored` lists parameters the capability mapping dropped, including attachments sent to a model without
  `vision` (the call is made without them; `request.attachments` still says what was meant to be sent).
- `model_batch_id` and `batch_custom_id` have no foreign key; batches are in memory.

## Rules

- The row is written in its own transaction (`REQUIRES_NEW`). Reason: a failed or abandoned caller transaction must
  still leave its call logged, because the call cost money and time.
- A failure to write the row MUST NOT change the outcome of the call: `LlmCallLog.writeQuietly` logs the problem and the
  call returns its result (with a null `callId`) or throws its own error.
- Request and response bodies MUST NOT contain API keys. They are built by the gateway, never copied from HTTP headers.
- A trace id groups the calls of one user-visible operation; `CallContext` carries it together with the optional
  book, conversation, message and parent call.

## Reading

- The list returns summaries only (no request, response or result bodies); fetch one row for the bodies.
- Pagination is keyset: the page carries `nextCursor`, an opaque position (start time and id of the last row), and the
  next request passes it as `cursor`. There is no total count and no offset. An invalid cursor is `CURSOR_INVALID`.
- Each supported filter has an index that ends in `(started_at DESC, id DESC)`, the sort key of the list. A new filter
  needs such an index.
- `GET /api/llm-calls?trace=<id>` returns every call of a trace.
