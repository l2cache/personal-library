# Model call log

Every model call writes one row to `llm_call`; the UI shows them at `/system/llm-calls`.

## Code locations

- `db/migration/V030_1__model_layer.sql` - tables `llm_call` and `prompt_revision`.
- `model/internal/LlmCallLog` (writes and reads), `LlmCallEntry`.
- `model/web/LlmCallsController` - `GET /api/llm-calls` (filters purpose, prompt, role, vendor, model, book,
  conversation, trace, status, from, to, limit, offset; newest first) and `GET /api/llm-calls/{id}`.

## What a row holds

Purpose, role, mode, prompt id, prompt version and revision id, requested and effective vendor and model,
`substituted`, status (`SUCCEEDED` / `ERROR`) and error text, token counts (input, output, cache read, cache write,
reasoning; null when the vendor does not report them), latency, trace id, parent call id, book / conversation / message
ids, batch id and custom id, and JSON for `parameters`, `request`, `response`, `result` plus the answer text.

- `vendor_requested` / `model_requested` are the request after override and role switch, before substitution.
- `vendor` / `model` are what the vendor reported answering (for example a dated model id), so they can differ from the
  catalog name even when nothing was substituted.
- `parameters.ignored` lists parameters the capability mapping dropped.
- `model_batch_id` and `batch_custom_id` have no foreign key; batches are in memory.

## Rules

- The row is written in its own transaction (`REQUIRES_NEW`). Reason: a failed or abandoned caller transaction must
  still leave its call logged, because the call cost money and time.
- Request and response bodies MUST NOT contain API keys. They are built by the gateway, never copied from HTTP headers.
- A trace id groups the calls of one user-visible operation; `CallContext` carries it together with the optional
  book, conversation, message and parent call.
- Failures are logged too: status `ERROR` with the translated error.

## Pitfalls

- The list endpoint returns summaries without request and response; fetch one row for the bodies.
- `GET /api/llm-calls?trace=<id>` returns every call of a trace.
