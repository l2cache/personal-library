package com.personallibrary.model.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Voyage AI reranking over plain HTTP ({@code POST https://api.voyageai.com/v1/rerank}), built only from the configured
 * key; the key is sent to the vendor's host only and a redirect is never followed. The caller's timeout bounds the whole
 * call: a request that gets HTTP 429, a 5xx or an I/O error is repeated once when time is left, so an interactive search
 * is not held up by the long backoff of an indexing call. {@code truncation} is off: a document over the model's context
 * is an error, never silently cut (the caller cuts documents to length first).
 */
final class VoyageRerankVendor implements RerankVendor {

    static final String KEY = "voyage";
    static final String PATH = "/v1/rerank";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration RETRY_PAUSE = Duration.ofMillis(300);

    private final String apiKey;
    private final URI endpoint;
    private final Duration defaultTimeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    VoyageRerankVendor(String apiKey, String baseUrl, Duration defaultTimeout) {
        this.apiKey = apiKey;
        String base = baseUrl == null || baseUrl.isBlank() ? VoyageEmbeddingVendor.DEFAULT_BASE_URL
                : baseUrl.replaceAll("/+$", "");
        this.endpoint = URI.create(base + PATH);
        this.defaultTimeout = defaultTimeout;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Response rerank(String model, String query, List<String> documents, Duration timeout) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", query);
        request.put("documents", documents);
        request.put("model", model);
        request.put("truncation", false);
        byte[] body = JSON.writeValueAsBytes(request);
        RawExchange exchange = new RawExchange().withoutMedia();
        long deadline = System.nanoTime() + (timeout == null ? defaultTimeout : timeout).toNanos();
        try {
            JsonNode answer = send(body, exchange, deadline);
            double[] scores = scores(answer, documents.size());
            Map<String, Object> raw = new LinkedHashMap<>();
            raw.put("model", answer.path("model").asString(model));
            raw.put("count", scores.length);
            return new Response(scores, new TokenUsage(answer.path("usage").path("total_tokens").asInt(0), null, null,
                    null, null), answer.path("model").asString(model), exchange.asCallResponse(raw));
        } catch (ModelException | IllegalStateException e) {
            throw new VendorFailure(e, exchange.asCallResponse(null));
        }
    }

    private JsonNode send(byte[] body, RawExchange exchange, long deadline) {
        ModelException last = null;
        Duration pause = RETRY_PAUSE;
        for (int attempt = 0; attempt < 2; attempt++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            RawExchange.Attempt record = exchange.begin(body);
            try {
                HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofNanos(remaining)).header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build(), HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                record.response(status, response.body());
                if (status / 100 == 2) {
                    try {
                        return JSON.readTree(response.body());
                    } catch (RuntimeException e) {
                        throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                                "Voyage answered HTTP " + status + " with a body that is not JSON");
                    }
                }
                if (status / 100 == 3) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_REDIRECT_REFUSED", "voyage answered HTTP "
                            + status + " with a redirect; not followed (the API key goes only to the vendor's own "
                            + "https host)");
                }
                if (status == 401 || status == 403) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_AUTH_FAILED",
                            "Voyage rejected the API key (HTTP " + status + ")");
                }
                if (status == 429) {
                    last = new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "VENDOR_RATE_LIMITED",
                            "The Voyage rate limit was hit (HTTP 429)");
                    Duration advised = VoyageEmbeddingVendor.retryAfter(response);
                    if (advised != null && advised.compareTo(pause) > 0) {
                        pause = advised; // the vendor's own Retry-After, when the deadline leaves room for it (below)
                    }
                } else if (status >= 500) {
                    last = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                            "Voyage answered HTTP " + status);
                } else {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED",
                            "Voyage answered HTTP " + status + ": " + errorDetail(response.body()));
                }
            } catch (HttpTimeoutException e) {
                record.failure("timed out");
                throw new ModelException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_CALL_TIMEOUT",
                        "Voyage did not answer within the time allowed");
            } catch (IOException e) {
                record.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
                last = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                        "The Voyage request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                        "The Voyage request was interrupted");
            }
            if (attempt == 0 && deadline - System.nanoTime() > pause.toNanos() + RETRY_PAUSE.toNanos() * 2) {
                try {
                    Thread.sleep(pause.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            } else {
                break;
            }
        }
        if (last == null) {
            last = new ModelException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_CALL_TIMEOUT",
                    "Voyage did not answer within the time allowed");
        }
        throw last;
    }

    /** One score per document, by {@code index}; an answer that misses or repeats a document is refused. */
    static double[] scores(JsonNode answer, int expected) {
        JsonNode data = answer.has("data") ? answer.get("data") : answer.get("results");
        if (data == null || !data.isArray() || data.size() != expected) {
            throw new IllegalStateException("Voyage answered " + (data == null || !data.isArray() ? "no result list"
                    : data.size() + " scores") + " for " + expected + " documents");
        }
        double[] scores = new double[expected];
        Arrays.fill(scores, Double.NaN);
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            JsonNode score = item.get("relevance_score");
            if (index < 0 || index >= expected || !Double.isNaN(scores[index]) || score == null
                    || !score.isNumber()) {
                throw new IllegalStateException("Voyage answered an unusable score (index " + index + ")");
            }
            scores[index] = score.asDouble();
        }
        return scores;
    }

    private static String errorDetail(byte[] body) {
        try {
            String detail = JSON.readTree(body).path("detail").asString("");
            return detail.isEmpty() ? "no detail" : detail;
        } catch (RuntimeException e) {
            return "no detail";
        }
    }
}
