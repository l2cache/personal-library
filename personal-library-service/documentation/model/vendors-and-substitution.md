# Vendors, roles and substitution

How a model call picks the vendor and model that answer it, and how the three gateways reach them.

## Code locations

- `model/` (public API) - `GenerationGateway`, `EmbeddingGateway`, `BatchGateway`, `PromptCall`, `GenerationResult`,
  `ModelOverride`, `ResolvedModel`, `ModelResolver`, `ModelCatalog`, `ModelCapabilities`, `ParameterMapper`.
- `model/internal/` - `DefaultGenerationGateway`, `DefaultEmbeddingGateway`, `StubBatchGateway`, `VendorRegistry`,
  `SpringAiGenerationVendor` with `AnthropicGenerationVendor` / `OpenAiGenerationVendor`, `OpenAiEmbeddingVendor`,
  `StubVendor`, `VendorErrors`.
- `model/web/ModelsController` - `GET /api/models`, `POST /api/models/test`.
- `application.yml` under `personal-library.models` - catalog, substitutions, defaults.

## Roles and vendors

A role is what a call needs: `generation` or `embeddings`. A vendor serves one or more roles and is available for a
role when its API key is present. Registered vendors: `anthropic` (generation), `openai` (generation, embeddings) and
`stub` (everything, offline). Spring AI auto-configuration is switched off (`spring.ai.model.*: none`); the adapters
build the Spring AI chat and embedding models themselves from `PL_ANTHROPIC_API_KEY` / `PL_OPENAI_API_KEY`, so a
missing key never fails startup.

## Resolution order

`ModelResolver` decides in this order; the first that applies wins:

1. an explicit `ModelOverride` on the call;
2. the role switch in configuration (a role pinned to a vendor and model);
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

## Capabilities and parameters

The catalog lists per model: roles, effort levels, whether temperature is accepted, context window, structured output,
tools and embedding dimensions. `ParameterMapper.apply` clamps an unsupported effort level to a supported one and drops
temperature for models that reject it; whatever was changed is recorded under `parameters.ignored` of the call row.
Callers therefore never need to know vendor quirks.

## Gateways

- `GenerationGateway.complete` / `stream` / `withTools` - render a prompt, resolve the model, call, log one row. A
  `withTools` exchange (the model asks for tools, the handler runs, the model continues) is **one** row; the number of
  vendor requests and the tool invocations are in `response.requests` and `response.toolInvocations`, and token usage
  is summed. After `maxRounds` the tool result tells the model the budget is exhausted; a model that keeps asking
  fails with `MODEL_TOOL_LOOP`.
- `EmbeddingGateway` - embeds texts with the configured embedding vendor (default `openai` / `text-embedding-3-small`,
  1536 dimensions). The stub vendor produces deterministic hashed vectors.
- `BatchGateway` - submits items and polls. Only the stub implementation exists: items are answered at submit and
  completion is delayed by `personal-library.models.stub.batch-latency`. The batch id is a plain UUID.

Structured output: when the prompt names a JSON schema the answer is validated; a violation is `MODEL_OUTPUT_INVALID`.

## Spring AI 2.1 behavior to know

- `ChatModel.call` returns tool-call requests without running the tools; `SpringAiGenerationVendor` runs the loop with
  `ToolCallingManager.executeToolCalls` itself.
- Vendor HTTP errors are translated by `VendorErrors`: 401/403 `VENDOR_AUTH_FAILED`, 429 `VENDOR_RATE_LIMITED`, others
  `MODEL_CALL_FAILED` (the cause is logged, never the key).

## How to add a vendor

1. Implement `GenerationVendor` (and `EmbeddingVendor` if it embeds) and register it in `VendorRegistry`.
2. Add its models to the catalog in `application.yml` and, if needed, a substitution entry.
3. Add a `live`-tagged test in `GenerationLiveTest` gated by `@EnabledIfEnvironmentVariable`.
