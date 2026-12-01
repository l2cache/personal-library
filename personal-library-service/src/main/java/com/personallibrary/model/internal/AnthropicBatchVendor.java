package com.personallibrary.model.internal;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.JsonNode;

/**
 * Anthropic Message Batches ({@code https://api.anthropic.com/v1/messages/batches}, documented at
 * platform.claude.com/docs/en/build-with-claude/batch-processing): up to 100,000 requests or 256 MB per batch, results
 * within 24 hours (else the requests expire), 50 % cheaper than the online API, results kept for 29 days. Request
 * {@code custom_id} is 1 to 64 characters of {@code [A-Za-z0-9_-]}. A batch carries no metadata, so a submit whose
 * answer was lost is found again by reading the {@code custom_id}s of the ended candidates (they start with our marker).
 */
final class AnthropicBatchVendor implements BatchVendor {

    static final String KEY = "anthropic";
    static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    private static final String PATH = "/v1/messages/batches";
    private static final int DEFAULT_MAX_TOKENS = 4096;

    private final BatchHttp http;

    AnthropicBatchVendor(String apiKey, String baseUrl, Duration timeout, String version) {
        this(apiKey, baseUrl, timeout, version, BatchHttp.DEFAULT_MAX_BODY_BYTES);
    }

    AnthropicBatchVendor(String apiKey, String baseUrl, Duration timeout, String version, long maxBodyBytes) {
        this.http = new BatchHttp(KEY, baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl,
                Map.of("x-api-key", apiKey, "anthropic-version", version), timeout, maxBodyBytes);
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public boolean supportsGeneration() {
        return true;
    }

    @Override
    public boolean supportsEmbeddings() {
        return false;
    }

    @Override
    public Limits limits() {
        // 100,000 requests or 256 MB, whichever comes first; we stay below with a margin for the envelope
        return new Limits(100_000, 250L * 1024 * 1024, Integer.MAX_VALUE);
    }

    @Override
    public long estimateBytes(Spec spec) {
        return BatchHttp.JSON.writeValueAsBytes(params(spec.generation())).length + 128L;
    }

    /** The {@code params} of one batch request: what {@code POST /v1/messages} would take. */
    static Map<String, Object> params(GenerationVendor.Request request) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("model", request.model());
        params.put("max_tokens", request.maxTokens() != null ? request.maxTokens() : DEFAULT_MAX_TOKENS);
        if (request.system() != null && !request.system().isBlank()) {
            params.put("system", request.system());
        }
        params.put("messages", List.of(Map.of("role", "user", "content", request.user())));
        if (request.temperature() != null) {
            params.put("temperature", request.temperature());
        }
        Map<String, Object> output = new LinkedHashMap<>();
        if (request.effort() != null) {
            output.put("effort", request.effort().key());
        }
        if (request.outputSchemaJson() != null) {
            output.put("format", Map.of("type", "json_schema", "schema",
                    BatchHttp.JSON.readTree(request.outputSchemaJson())));
        }
        if (!output.isEmpty()) {
            params.put("output_config", output);
        }
        return params;
    }

    @Override
    public Created submit(UUID marker, boolean embeddings, String model, List<Spec> specs) {
        List<Map<String, Object>> requests = new ArrayList<>();
        for (Spec spec : specs) {
            if (!spec.generation().attachments().isEmpty()) {
                throw new ModelException(org.springframework.http.HttpStatus.BAD_REQUEST, "MODEL_REQUEST_REJECTED",
                        "A request with attachments cannot go to a batch");
            }
            requests.add(Map.of("custom_id", spec.customId(), "params", params(spec.generation())));
        }
        JsonNode created;
        try {
            created = http.json("POST", PATH, Map.of("requests", requests));
        } catch (ModelException e) {
            throw BatchHttp.refusal(KEY, "requests", e);
        }
        return new Created(created.path("id").asString(), instant(created.path("created_at")),
                instant(created.path("expires_at")));
    }

    @Override
    public Object payload(Spec spec) {
        return Map.of("custom_id", spec.customId(), "params", params(spec.generation()));
    }

    @Override
    public Status status(String id) {
        JsonNode batch = http.json("GET", PATH + "/" + id, null);
        JsonNode counts = batch.path("request_counts");
        int succeeded = counts.path("succeeded").asInt(0);
        int errored = counts.path("errored").asInt(0);
        int canceled = counts.path("canceled").asInt(0);
        int expired = counts.path("expired").asInt(0);
        int processing = counts.path("processing").asInt(0);
        int total = succeeded + errored + canceled + expired + processing;
        String state = batch.path("processing_status").asString("");
        return new Status("ended".equals(state) ? State.ENDED : State.IN_PROGRESS, succeeded,
                errored + canceled + expired, total, instant(batch.path("expires_at")),
                expired > 0 ? "expired" : canceled > 0 ? "canceled" : state);
    }

    @Override
    public List<Result> results(String id, boolean embeddings) {
        String lines = new String(http.bytes(PATH + "/" + id + "/results"), StandardCharsets.UTF_8);
        List<Result> results = new ArrayList<>();
        for (String line : lines.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode node = BatchHttp.JSON.readTree(line);
            results.add(result(node.path("custom_id").asString(), node.path("result")));
        }
        return results;
    }

    static Result result(String customId, JsonNode result) {
        String type = result.path("type").asString("");
        switch (type) {
            case "succeeded" -> {
                JsonNode message = result.path("message");
                StringBuilder text = new StringBuilder();
                for (JsonNode block : message.path("content")) {
                    if ("text".equals(block.path("type").asString())) {
                        text.append(block.path("text").asString(""));
                    }
                }
                JsonNode usage = message.path("usage");
                return new Result(customId, Outcome.SUCCEEDED, text.toString(),
                        message.path("stop_reason").asString(null),
                        new TokenUsage(optional(usage, "input_tokens"), optional(usage, "output_tokens"),
                                optional(usage, "cache_read_input_tokens"),
                                optional(usage, "cache_creation_input_tokens"), null),
                        message.path("model").asString(null), null, null, null, result);
            }
            case "errored" -> {
                JsonNode error = result.path("error").path("error");
                if (error.isMissingNode()) {
                    error = result.path("error");
                }
                return new Result(customId, Outcome.ERRORED, null, null, TokenUsage.NONE, null, null,
                        error.path("type").asString("error"), error.path("message").asString("The request failed"),
                        result);
            }
            case "canceled" -> {
                return new Result(customId, Outcome.CANCELED, null, null, TokenUsage.NONE, null, null, "canceled",
                        "The batch was cancelled before this request was sent to the model", result);
            }
            default -> {
                return new Result(customId, Outcome.EXPIRED, null, null, TokenUsage.NONE, null, null, "expired",
                        "The request expired before the batch finished (24 hours)", result);
            }
        }
    }

    private static Integer optional(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asInt() : null;
    }

    @Override
    public void cancel(String id) {
        http.json("POST", PATH + "/" + id + "/cancel", null);
    }

    @Override
    public List<Candidate> find(UUID marker, Instant since) {
        List<Candidate> found = new ArrayList<>();
        String after = null;
        for (int page = 0; page < 10; page++) {
            JsonNode list = http.json("GET", PATH + "?limit=100" + (after == null ? "" : "&after_id=" + after), null);
            boolean older = false;
            for (JsonNode batch : list.path("data")) {
                Instant created = instant(batch.path("created_at"));
                if (created != null && created.isBefore(since)) {
                    older = true;
                    continue;
                }
                JsonNode counts = batch.path("request_counts");
                int total = counts.path("processing").asInt(0) + counts.path("succeeded").asInt(0)
                        + counts.path("errored").asInt(0) + counts.path("canceled").asInt(0)
                        + counts.path("expired").asInt(0);
                found.add(new Candidate(batch.path("id").asString(), created, instant(batch.path("expires_at")),
                        false, total));
            }
            if (older || !list.path("has_more").asBoolean(false)) {
                break;
            }
            after = list.path("last_id").asString(null);
            if (after == null) {
                break;
            }
        }
        return found;
    }

    @Override
    public Optional<Boolean> carries(String id, UUID marker) {
        if (status(id).state() != State.ENDED) {
            return Optional.empty(); // the requests of a running batch cannot be read yet
        }
        // every custom id of a batch of ours starts with its marker: the first line decides, the rest is not downloaded
        String line = http.firstLine(PATH + "/" + id + "/results");
        if (line == null) {
            return Optional.of(false);
        }
        return Optional.of(BatchHttp.JSON.readTree(line).path("custom_id").asString("").startsWith(marker.toString()));
    }

    private static Instant instant(JsonNode node) {
        return node.isString() ? Instant.parse(node.asString()) : null;
    }
}
