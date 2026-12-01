package com.personallibrary.model.internal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.JsonNode;

/**
 * The batch APIs that work with an uploaded JSONL file: OpenAI (platform.openai.com/docs/guides/batch: chat completions
 * and embeddings, up to 50,000 requests and 200 MB per file, window 24 h, 50 % cheaper) and Voyage
 * (docs.voyageai.com/docs/batch-inference: embeddings, up to 100,000 inputs per batch, window 12 h, 33 % cheaper, public
 * preview). Both: {@code POST /v1/files} ({@code purpose=batch}), {@code POST /v1/batches} with the file id and metadata,
 * {@code GET /v1/batches/{id}}, {@code POST /v1/batches/{id}/cancel}, results in the output file and failures in the
 * error file (each line has the {@code custom_id}; the order is not the input's). The batch metadata carries our marker
 * ({@code pl_batch}), so a lost submit is found by listing the batches.
 */
final class FileBatchVendor implements BatchVendor {

    /** What differs between the two vendors. */
    record Dialect(String key, String defaultBaseUrl, String completionWindow, boolean generation, Limits limits,
            boolean voyageStyle) {
    }

    static final Dialect OPENAI = new Dialect("openai", "https://api.openai.com", "24h", true,
            new Limits(50_000, 190L * 1024 * 1024, 50_000), false);
    static final Dialect VOYAGE = new Dialect("voyage", "https://api.voyageai.com", "12h", false,
            new Limits(100_000, 100L * 1024 * 1024, 100_000), true);

    static final String MARKER_KEY = "pl_batch";

    private final Dialect dialect;
    private final BatchHttp http;

    FileBatchVendor(Dialect dialect, String apiKey, String baseUrl, Duration timeout) {
        this(dialect, apiKey, baseUrl, timeout, BatchHttp.DEFAULT_MAX_BODY_BYTES);
    }

    FileBatchVendor(Dialect dialect, String apiKey, String baseUrl, Duration timeout, long maxBodyBytes) {
        this.dialect = dialect;
        this.http = new BatchHttp(dialect.key(), baseUrl == null || baseUrl.isBlank() ? dialect.defaultBaseUrl()
                : baseUrl, Map.of("Authorization", "Bearer " + apiKey), timeout, maxBodyBytes);
    }

    @Override
    public String key() {
        return dialect.key();
    }

    @Override
    public boolean supportsGeneration() {
        return dialect.generation();
    }

    @Override
    public boolean supportsEmbeddings() {
        return true;
    }

    @Override
    public Limits limits() {
        return dialect.limits();
    }

    @Override
    public long estimateBytes(Spec spec) {
        return line(spec, spec.customId()).length() + 1L;
    }

    @Override
    public Object payload(Spec spec) {
        return BatchHttp.JSON.readTree(line(spec, spec.customId()));
    }

    /** One line of the input file. */
    String line(Spec spec, String customId) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("custom_id", customId);
        if (spec.generation() != null) {
            line.put("method", "POST");
            line.put("url", "/v1/chat/completions");
            line.put("body", chatBody(spec.generation()));
        } else {
            if (!dialect.voyageStyle()) {
                line.put("method", "POST");
                line.put("url", "/v1/embeddings");
            }
            line.put("body", embeddingBody(spec.embedding()));
        }
        return BatchHttp.JSON.writeValueAsString(line);
    }

    /** The body of a chat completions request, as Spring AI sends it online. */
    static Map<String, Object> chatBody(GenerationVendor.Request request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.model());
        List<Map<String, Object>> messages = new ArrayList<>();
        if (request.system() != null && !request.system().isBlank()) {
            messages.add(Map.of("role", "system", "content", request.system()));
        }
        messages.add(Map.of("role", "user", "content", request.user()));
        body.put("messages", messages);
        if (request.maxTokens() != null) {
            body.put("max_completion_tokens", request.maxTokens());
        }
        if (request.temperature() != null) {
            body.put("temperature", request.temperature());
        }
        if (request.effort() != null) {
            body.put("reasoning_effort", request.effort().key());
        }
        if (request.outputSchemaJson() != null) {
            body.put("response_format", Map.of("type", "json_schema", "json_schema", Map.of("name", "answer",
                    "strict", true, "schema", BatchHttp.JSON.readTree(request.outputSchemaJson()))));
        }
        return body;
    }

    private Map<String, Object> embeddingBody(Embedding embedding) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("input", embedding.texts());
        if (!dialect.voyageStyle()) { // Voyage states model and parameters once, for the whole batch
            body.put("model", embedding.model());
            body.put("encoding_format", "float");
            if (embedding.dimensions() != null) {
                body.put("dimensions", embedding.dimensions());
            }
        }
        return body;
    }

    @Override
    public Created submit(UUID marker, boolean embeddings, String model, List<Spec> specs) {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        for (Spec spec : specs) {
            file.writeBytes((line(spec, spec.customId()) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        JsonNode uploaded;
        try {
            uploaded = http.upload("/v1/files", "batch", marker + ".jsonl", file.toByteArray());
        } catch (ModelException e) {
            throw BatchHttp.refusal(dialect.key(), embeddings ? "embeddings" : "requests", e);
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("input_file_id", uploaded.path("id").asString());
        request.put("endpoint", embeddings ? "/v1/embeddings" : "/v1/chat/completions");
        request.put("completion_window", dialect.completionWindow());
        request.put("metadata", Map.of(MARKER_KEY, marker.toString()));
        if (dialect.voyageStyle()) {
            Embedding first = specs.get(0).embedding();
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("model", model);
            params.put("input_type", EmbeddingGateway.Purpose.QUERY == first.purpose() ? "query" : "document");
            params.put("truncation", false);
            if (first.dimensions() != null) {
                params.put("output_dimension", first.dimensions());
            }
            request.put("request_params", params);
        }
        JsonNode batch;
        try {
            batch = http.json("POST", "/v1/batches", request);
        } catch (ModelException e) {
            throw BatchHttp.refusal(dialect.key(), embeddings ? "embeddings" : "requests", e);
        }
        return new Created(batch.path("id").asString(), seconds(batch.path("created_at")),
                seconds(batch.path("expires_at")));
    }

    @Override
    public Status status(String id) {
        JsonNode batch = http.json("GET", "/v1/batches/" + id, null);
        String state = batch.path("status").asString("");
        JsonNode counts = batch.path("request_counts");
        State mapped = switch (state) {
            case "completed", "expired", "cancelled" -> State.ENDED;
            case "failed" -> State.FAILED;
            default -> State.IN_PROGRESS;
        };
        String detail = state;
        if (mapped == State.FAILED) {
            String error = batch.path("errors").path("data").path(0).path("message").asString("");
            detail = error.isEmpty() ? "failed" : "failed: " + error;
        }
        return new Status(mapped, counts.path("completed").asInt(0), counts.path("failed").asInt(0),
                counts.path("total").asInt(0), seconds(batch.path("expires_at")), detail);
    }

    @Override
    public List<Result> results(String id, boolean embeddings) {
        JsonNode batch = http.json("GET", "/v1/batches/" + id, null);
        List<Result> results = new ArrayList<>();
        String output = batch.path("output_file_id").asString(null);
        String errors = batch.path("error_file_id").asString(null);
        if (output != null) {
            for (JsonNode line : lines(http.bytes("/v1/files/" + output + "/content"))) {
                results.add(result(line, embeddings));
            }
        }
        if (errors != null) {
            for (JsonNode line : lines(http.bytes("/v1/files/" + errors + "/content"))) {
                results.add(result(line, embeddings));
            }
        }
        return results;
    }

    private static List<JsonNode> lines(byte[] file) {
        List<JsonNode> lines = new ArrayList<>();
        for (String line : new String(file, StandardCharsets.UTF_8).split("\n")) {
            if (!line.isBlank()) {
                lines.add(BatchHttp.JSON.readTree(line));
            }
        }
        return lines;
    }

    static Result result(JsonNode line, boolean embeddings) {
        String customId = line.path("custom_id").asString();
        JsonNode response = line.path("response");
        int status = response.path("status_code").asInt(0);
        JsonNode body = response.path("body");
        if (status == 200 && !body.isMissingNode()) {
            JsonNode usage = body.path("usage");
            if (embeddings) {
                List<float[]> vectors = vectors(body.path("data"));
                int tokens = usage.path("total_tokens").asInt(usage.path("prompt_tokens").asInt(0));
                return new Result(customId, Outcome.SUCCEEDED, null, null, new TokenUsage(tokens, null, null, null,
                        null), body.path("model").asString(null), vectors, null, null, line);
            }
            JsonNode choice = body.path("choices").path(0);
            Integer reasoning = usage.path("completion_tokens_details").path("reasoning_tokens").isNumber()
                    ? usage.path("completion_tokens_details").path("reasoning_tokens").asInt() : null;
            Integer cached = usage.path("prompt_tokens_details").path("cached_tokens").isNumber()
                    ? usage.path("prompt_tokens_details").path("cached_tokens").asInt() : null;
            return new Result(customId, Outcome.SUCCEEDED, choice.path("message").path("content").asString(""),
                    choice.path("finish_reason").asString(null),
                    new TokenUsage(number(usage, "prompt_tokens"), number(usage, "completion_tokens"), cached, null,
                            reasoning),
                    body.path("model").asString(null), null, null, null, line);
        }
        JsonNode error = line.path("error");
        if (error.isNull() || error.isMissingNode()) {
            error = body.path("error");
        }
        String code = error.path("code").asString("");
        String message = error.path("message").asString("");
        if (message.isEmpty() && status != 0) {
            message = "The vendor answered HTTP " + status + " for this request";
        }
        boolean expired = "batch_expired".equals(code);
        return new Result(customId, expired ? Outcome.EXPIRED : Outcome.ERRORED, null, null, TokenUsage.NONE, null,
                null, code.isEmpty() ? "error" : code, message.isEmpty() ? "The request failed" : message, line);
    }

    private static Integer number(JsonNode node, String field) {
        return node.path(field).isNumber() ? node.path(field).asInt() : null;
    }

    /** The vectors of an embeddings response in the order of the inputs ({@code index} decides). */
    static List<float[]> vectors(JsonNode data) {
        float[][] ordered = new float[data.size()][];
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            JsonNode embedding = item.path("embedding");
            if (index < 0 || index >= ordered.length || ordered[index] != null || !embedding.isArray()) {
                throw new IllegalStateException("The vendor answered an unusable vector (index " + index + ")");
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            ordered[index] = vector;
        }
        List<float[]> vectors = new ArrayList<>(ordered.length);
        for (float[] vector : ordered) {
            vectors.add(vector);
        }
        return vectors;
    }

    @Override
    public void cancel(String id) {
        http.json("POST", "/v1/batches/" + id + "/cancel", null);
    }

    @Override
    public List<Candidate> find(UUID marker, Instant since) {
        List<Candidate> found = new ArrayList<>();
        String after = null;
        for (int page = 0; page < 10; page++) {
            JsonNode list = http.json("GET", "/v1/batches?limit=100" + (after == null ? "" : "&after=" + after), null);
            boolean older = false;
            for (JsonNode batch : list.path("data")) {
                Instant created = seconds(batch.path("created_at"));
                if (created != null && created.isBefore(since)) {
                    older = true;
                    continue;
                }
                if (marker.toString().equals(batch.path("metadata").path(MARKER_KEY).asString(null))) {
                    found.add(new Candidate(batch.path("id").asString(), created, seconds(batch.path("expires_at")),
                            true));
                }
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

    private static Instant seconds(JsonNode node) {
        return node.isNumber() ? Instant.ofEpochSecond(node.asLong()) : null;
    }

    /** Used by tests: whether a thrown failure means "the vendor did not take the request". */
    static boolean refused(ModelException e) {
        return switch (e.code()) {
            case "VENDOR_AUTH_FAILED", "MODEL_REQUEST_REJECTED", "VENDOR_RATE_LIMITED", "VENDOR_REDIRECT_REFUSED" -> true;
            default -> false;
        };
    }
}
