# Vendors, roles and substitution

How a model call picks the vendor and model that answer it, and how the three gateways reach them.

## Code locations

- `model/` (public API) - `GenerationGateway`, `ClassificationGateway` ([classification.md](classification.md)),
  `EmbeddingGateway`, `RerankGateway`, `BatchGateway` ([batch.md](batch.md)), `PromptCall`, `GenerationResult`,
  `ModelOverride`, `ResolvedModel`, `ModelResolver`, `ModelCatalog`, `ModelCapabilities`, `ParameterMapper`.
- `model/internal/` - `DefaultGenerationGateway`, `DefaultEmbeddingGateway`, `BatchService`, `VendorRegistry`,
  `SpringAiGenerationVendor` with `AnthropicGenerationVendor` / `OpenAiGenerationVendor`, `OpenAiEmbeddingVendor`, `DefaultRerankGateway` with `VoyageRerankVendor`,
  `DefaultClassificationGateway` with `TypeSafeDecisionVendor` / `OpenAiDecisionVendor` / `StubDecisionVendor`,
  `StubVendor`, `VendorErrors`, `DecisionErrors`.
- `model/ModelStatus` (public read port, `ModelsOverview`) - what `system/web/ModelsController` shows at `GET /api/models`; `POST /api/models/test` runs the `system/ping` prompt through `GenerationGateway`.
- `application.yml` under `personal-library.models` - catalog, substitutions, defaults.

## Voyage embeddings

`VoyageEmbeddingVendor` (key `voyage`, model `voyage-4`, 1024 dimensions by default, 32K token context; 1,000 texts and
320K tokens per request) calls **only** `POST https://api.voyageai.com/v1/embeddings` with `Authorization: Bearer <key>`
(`personal-library.vendors.voyage.base-url` exists for tests; production uses the official host). The body is `input`,
`model`, `input_type` (`document` for chunks, `query` for questions), `truncation: false` (a text over the context is
an error, never silently cut) and `output_dimension` when the catalog names one; the answer is ordered by `index`, tokens
come from `usage.total_tokens`. Retries: a 429 or 5xx or an I/O error is repeated up to `max-retries` (6) times with exponential
backoff from 2 s plus jitter, at least the `Retry-After` the vendor sent, at most 60 s; 401/403 is `VENDOR_AUTH_FAILED` at once; another 4xx
is a final `MODEL_CALL_FAILED`; an exhausted 429 is `VENDOR_RATE_LIMITED`. A 2xx answer whose body is not JSON is a `MODEL_CALL_FAILED` (never a crash). `Retry-After` is read as seconds or as an HTTP
date. Limits per model (`DefaultEmbeddingGateway.limits`, https://docs.voyageai.com/reference/embeddings-api): 1,000 texts
per request; tokens per request `voyage-4` 320K, `voyage-4-large` 120K, `voyage-4-lite` 1M. Account limits
(https://docs.voyageai.com/docs/rate-limits): per organization, `voyage-4` 8M tokens and 2,000 requests per minute (tier 1,
payment method on file; tier 2 doubles it after $100 billed, tier 3 triples it after $1,000), `voyage-4-lite` 16M,
`voyage-4-large` 3M tokens per minute. The page names no lower limit for an account without a payment method, so the owner
should add one. A first indexing of 300K tokens is far below them; `personal-library.vendors.voyage.tokens-per-minute`
(default 0 = no pacing) spaces the requests inside the adapter when a lower limit applies. A rate limit that persists is
handled by the `EMBED` waiting mode, not by failing the book. Every attempt is recorded in the call log
(`RawExchange`), the vectors are not. Tests: `VoyageEmbeddingVendorTest` (local HTTP server), live `EmbeddingLiveTest`.

## Voyage reranking

`VoyageRerankVendor` (key `voyage`, model `rerank-2.5`, role `reranking`) calls only `POST https://api.voyageai.com/v1/rerank`
with `Authorization: Bearer <key>` (`personal-library.vendors.voyage.base-url` is for tests). The body is `query`,
`documents`, `model` and `truncation: false` (the caller cuts documents to length); the answer's `data[].relevance_score` is
read by `index`, an answer that misses or repeats a document is refused, and the tokens are `usage.total_tokens`. The
caller's timeout bounds the whole call (`RerankGateway.Call.timeout`): a 429, a 5xx or an I/O error is repeated once when time
is left (after 300 ms, or after the `Retry-After` of a 429 when the deadline leaves room for it; when it does not, the call ends with `VENDOR_RATE_LIMITED` at once), a timeout is `MODEL_CALL_TIMEOUT` (504) at once, 401/403 is `VENDOR_AUTH_FAILED`, another 4xx is
`MODEL_REQUEST_REJECTED`, a 3xx is `VENDOR_REDIRECT_REFUSED` (never followed). `DefaultRerankGateway.limits` (the vendor's
reranker API reference): 1,000 documents and 600K tokens per request for `rerank-2.5` and its lite model (the query counts once per
document; the request's characters are taken as the upper bound of its tokens), 300K for an unknown model; a larger request is `MODEL_REQUEST_TOO_LARGE` before the vendor is reached. Each call is one
`llm_call` row (role `reranking`, mode `RERANK`, the purpose of the caller, `SEARCH_RERANK` for passage search) with the query, the
documents (as lengths, hashes and chunk ids, like embedding inputs), the scores in `result` and the tokens Voyage reported. The application keeps no price table: the tokens are in the row
and the cost is read from them (Voyage lists `rerank-2.5` at $0.05 per million tokens). No other vendor serves the role, so the Voyage
substitution (`openai`) does not apply: without a key the call is `MODEL_VENDOR_UNAVAILABLE`, which the retriever reports
([../retrieval/passage-retrieval.md](../retrieval/passage-retrieval.md)). The reranker is chosen by
`personal-library.retrieval.rerank.vendor` and `.model`; it has no runtime switch.

## Roles and vendors

A role is what a call needs: `generation`, `classification` (typed decisions), `embeddings` or `reranking`. A vendor serves one or
more roles and is available for a role when its API key is present. Registered vendors: `anthropic` (generation),
`openai` (generation, classification, embeddings), `voyage` (embeddings, reranking), `typesafe` (classification) and `stub` (everything, offline). Spring
AI auto-configuration is switched off (`spring.ai.model.*: none`); the adapters build the Spring AI chat, embedding and
decision models themselves from `PL_ANTHROPIC_API_KEY` / `PL_OPENAI_API_KEY` / `PL_VOYAGE_API_KEY` / `PL_TYPESAFE_API_KEY`, so a missing key
never fails startup and nothing calls a vendor at startup.

### Classification vendors

Both are peers behind Spring AI 2.1's `DecisionModel`; module code never sees Spring AI types.

- `typesafe` (TypeSafe System One, the model Jev): `SystemOneDecisionModel` over `SystemOneClient`, base URL
  `personal-library.vendors.typesafe.base-url`, model `jev-1.14.0` pinned in the decision files (`jev-latest` is in the
  catalog for experiments). Questions map to `noul` (with `criteria.true/false`), `choice` and `score` (levels sent as
  `{label, description}` objects, which the API accepts). Retry hint on 429: `retry-after-ms` and `Retry-After` are
  honoured; 529 and 5xx follow the profile's backoff.
- `openai` (Decisions API): `OpenAiDecisionModel` over `openai-java`, model `gpt-6-luna`, `POST {base-url}/decisions`.
  Questions map to `predicate` (the yes/no criteria become lines of its instructions), `choice` and `score`. The score
  value is a level index; levels with probability 0 are omitted from `probabilities` and padded back.
- `stub`: [stub-vendor.md](stub-vendor.md).

Substitution default: `typesafe` becomes `openai` / `gpt-6-luna`, only while the TypeSafe key is absent. The deliberate
switch is the role switch `personal-library.models.roles.classification: {vendor: openai, model: gpt-6-luna}`, which
sends every decision file to OpenAI while the file still records what it requested. Decision thresholds can differ per
vendor (`accept-at-by-vendor`, [decision-files.md](decision-files.md)).

## Resolution order

`ModelResolver` decides in this order; the first that applies wins:

1. an explicit `ModelOverride` on the call;
2. the role switch: the owner's runtime switch (below) if set, else the one in configuration (a role pinned to a vendor and model);
3. the vendor and model in the prompt frontmatter;
4. substitution, only when the requested vendor has **no key**: `personal-library.models.substitutions.<vendor>` names
   the replacement vendor and model.

Rules:

- A key that is present but rejected (HTTP 401/403) MUST fail with `VENDOR_AUTH_FAILED` and MUST NOT be substituted.
  Reason: a wrong key is a configuration error the owner must see, not a reason to silently spend on another vendor.
- With `strict-vendors: true` substitution is off and a missing key fails with `MODEL_VENDOR_UNAVAILABLE`.
- Under the `stub` profile every call is answered by the stub vendor, but the log still records the vendor and model
  that were requested.
- An unknown vendor fails with `MODEL_VENDOR_UNKNOWN`; a model missing from the catalog of a known vendor gets
  conservative capabilities (nothing optional) or `MODEL_NOT_IN_CATALOG` where the catalog is required.

`ResolvedModel` carries requested and effective vendor and model, the decision source and a substitution reason; the
call log stores both pairs ([llm-call-log.md](llm-call-log.md)).

## Runtime role switch

The owner can switch the `generation` and `classification` roles from Settings, "Models", without a restart:
`PUT /api/models/roles/{role}` with `{vendor, model?}` (the vendor's first catalog model of the role when `model` is
left out) and `DELETE /api/models/roles/{role}` to clear it; both answer the models overview. It is stored in
`user_settings` (`generation_vendor/_model`, `classification_vendor/_model`; null = not switched, check constraint:
vendor and model are both set or both null) and read on every resolution through `RoleSwitches`
(implemented by `UserSettingsService`; `ModelResolver` takes it as an optional dependency, so `model` does not depend on
`system`). The runtime switch replaces a configured switch of the same role; clearing it returns to the configuration (or,
without one, to the vendor each file requests). `ROLE_SWITCH_INVALID` (400): unknown vendor, a vendor that does not
serve the role, a model that is not a catalog model of the role, a role other than generation and classification.
Embeddings are not switched this way: they follow the embedding space ([../processing/embedding-spaces.md](../processing/embedding-spaces.md)).

`GET /api/models` has `roleEffects`, one entry per switchable role, resolved for the shipped reference file of the role
(`system/ping`, `system/ping-decision`): `file*` is what the file itself asks for, `switch*` the switch in force and
its source (`runtime` or `configuration`), `requested*` what is requested after the switch, `vendor`/`model` who
answers and `substituted` / `substitutionReason` (a key is missing). `roleSwitches` lists the switches in force with
their `source`. After a classification switch the thresholds of decisions follow the answering vendor
(`accept-at-by-vendor`) with no further step, because acceptance reads the vendor of the answer. The call log of a call made
under a switch records the requested pair (switch) and the answering pair, source `role-switch`.

A generation call destined for a vendor batch resolves its vendor and model through the same `ModelResolver` when the batch
is prepared (`BatchService.prepare` calls `DefaultGenerationGateway.prepare`): a switch applies to work submitted after it,
and a batch already at the vendor stays with the vendor it was sent to.

## Capabilities and parameters

The catalog lists per model: roles, effort levels, whether temperature is accepted, context window, structured output,
tools, image input (`vision`) and embedding dimensions. A call with `PromptCall.attachments` to a model without `vision`
is made without the images (text-only fallback) and says so under `parameters.ignored`; the adapters of Anthropic and
OpenAI pass images as Spring AI media of the user message, the stub accepts and records them. `ParameterMapper.apply` clamps an unsupported effort level to a supported one and drops
temperature for models that reject it; whatever was changed is recorded under `parameters.ignored` of the call row.
Callers therefore never need to know vendor quirks.

## Gateways

- `ClassificationGateway.decide` - see [classification.md](classification.md).
- `GenerationGateway.complete` / `stream` / `withTools` - render a prompt, resolve the model, call, log one row. A
  `withTools` exchange (the model asks for tools, the handler runs, the model continues) is **one** row; the number of
  vendor requests and the tool invocations are in `response.mapped.requests` and `response.mapped.toolInvocations`, and token usage
  is summed. A tool handler that throws does not abort the call: the model receives the failure as the tool result,
  the loop stays bounded by `maxRounds`, and the tokens of earlier rounds are kept. After `maxRounds` the tool result tells the model the budget is exhausted; a model that keeps asking
  fails with `MODEL_TOOL_LOOP`.
- `EmbeddingGateway` - embeds texts with the configured embedding vendor (default `voyage` / `voyage-4`, 1024
  dimensions; without `PL_VOYAGE_API_KEY` it is substituted by `openai` / `text-embedding-3-small`, 1536 dimensions).
  `defaultModel()` returns the model after substitution (vendor, model, dimensions: the embedding space) and `limits(vendor, model)`
  what one request may hold. `Call.purpose` is `DOCUMENT` (chunks) or `QUERY` (questions). The stub vendor produces deterministic hashed vectors of the size of the model that was
  **requested** (the catalog `dimensions`), so a test can vary the embedding space by naming another model.
- `RerankGateway` - scores documents against a query (`rerank(Call)`, `resolve`, `limits`), logs one row and throws a `ModelException` on failure; used by the passage retriever.
- `BatchGateway` - durable vendor batches for generation prompts and embeddings: Anthropic Message Batches, the OpenAI Batch
  API and Voyage batch inference, and the stub. Never for decisions. See [batch.md](batch.md).

Structured output: when the prompt declares `output-schema` the gateway validates the answer against that JSON schema
(networknt json-schema-validator), for every vendor including the stub. An answer that is not JSON or violates the
schema is `MODEL_OUTPUT_INVALID`; its row keeps the response and is marked `ERROR`.

Finish reason: `GenerationResult.finishReason()` is the reason the vendor gave for stopping (`stop`, `end_turn`,
`length`, `max_tokens`, ...; also in the call row's result). `GenerationResult.truncated()` (and
`ModelException.truncated()` on a `MODEL_OUTPUT_INVALID`, whose `finishReason()` is the reason of the invalid answer)
is true for a length stop, so a caller can tell an answer cut off at the output limit from one that is invalid for
another reason.

Streaming: `stream` hands deltas to the caller's sink. If the sink throws, the call is logged as `CANCELLED` with the
text delivered so far and the sink's exception is rethrown unchanged; if the vendor fails mid-stream the row is
`ERROR` with the partial text and the tokens known so far, and the translated error is thrown.

## Spring AI 2.1 behavior to know

- `ChatModel.call` returns tool-call requests without running the tools; `SpringAiGenerationVendor` runs the loop with
  `ToolCallingManager.executeToolCalls` itself.
- Vendor HTTP errors are translated by `VendorErrors`: 401/403 `VENDOR_AUTH_FAILED`, 429 `VENDOR_RATE_LIMITED`, others
  `MODEL_CALL_FAILED` (the cause is logged, never the key).
- **No client follows a redirect; a key goes only to its vendor's origin.** OkHttp (the Anthropic and OpenAI SDK clients)
  follows redirects by default and strips only `Authorization` on another host, not `x-api-key`, and the Spring AI builders
  have no setting for it. `OkHttpNoRedirect` (the last interceptor of the Anthropic and OpenAI generation, embedding and
  decision clients) therefore sends each request through a client with `followRedirects(false)` and `followSslRedirects(false)`
  that takes its connect, read, write and call timeouts from the calling client, relays a cancel of the calling call to its own
  call (a watcher polls every 20 ms; closing the response body, which is how the sync client and Spring AI stop a stream, reaches
  the upstream connection directly), and turns a 3xx into `VENDOR_REDIRECT_REFUSED`
  ("<vendor> answered HTTP 307 redirecting to <scheme>://<host>; not followed"; never the path, query or key; not retried).
  The Voyage embedding client and the TypeSafe decision client use the JDK `HttpClient` (default `Redirect.NEVER`); Voyage maps
  a 3xx the same way, `BatchHttp` follows only a batch file download (see `batch.md`). `NoRedirectContractTest` and
  `VoyageEmbeddingVendorTest` assert that a second server behind a 307 receives no request.

## How to add a vendor

1. Implement `GenerationVendor` (and `EmbeddingVendor` if it embeds, `DecisionVendor` or a `SpringAiDecisionVendor`
   if it classifies) and register it in `VendorRegistry`, including its roles in `adapters()`.
2. Add its models to the catalog in `application.yml` and, if needed, a substitution entry.
3. Add a `live`-tagged test (`GenerationLiveTest`, or a decision live test) gated by `@EnabledIfEnvironmentVariable`.
