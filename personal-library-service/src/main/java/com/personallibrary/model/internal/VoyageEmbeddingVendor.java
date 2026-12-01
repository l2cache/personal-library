package com.personallibrary.model.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Voyage AI embeddings over plain HTTP ({@code https://api.voyageai.com/v1/embeddings}), built only from the
 * configured key; the key is sent to the vendor's host only. Documents and queries use Voyage's {@code input_type}.
 * A request that gets HTTP 429, a 5xx or no answer is repeated with exponential backoff (the vendor's
 * {@code Retry-After} wins when it is longer) up to {@code maxRetries} times; 4xx other than 429 are final. Every
 * attempt is recorded in the call log's raw exchange.
 */
final class VoyageEmbeddingVendor implements EmbeddingVendor {

    static final String KEY = "voyage";
    static final String DEFAULT_BASE_URL = "https://api.voyageai.com";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(60);

    private final String apiKey;
    private final URI endpoint;
    private final Duration timeout;
    private final int maxRetries;
    private final Duration initialBackoff;
    private final HttpClient http;
    private final Sleeper sleeper;
    private final int tokensPerMinute;
    /** Requests of the last minute: {time in ms, estimated tokens}. */
    private final java.util.ArrayDeque<long[]> window = new java.util.ArrayDeque<>();

    /** Waits between attempts; replaced in tests. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    VoyageEmbeddingVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries, Duration initialBackoff,
            int tokensPerMinute) {
        this(apiKey, baseUrl, timeout, maxRetries, initialBackoff, d -> Thread.sleep(d), tokensPerMinute);
    }

    VoyageEmbeddingVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries, Duration initialBackoff,
            Sleeper sleeper) {
        this(apiKey, baseUrl, timeout, maxRetries, initialBackoff, sleeper, 0);
    }

    VoyageEmbeddingVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries, Duration initialBackoff,
            Sleeper sleeper, int tokensPerMinute) {
        this.tokensPerMinute = tokensPerMinute;
        this.apiKey = apiKey;
        String base = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.replaceAll("/+$", "");
        this.endpoint = URI.create(base + VoyageRequests.PATH);
        this.timeout = timeout;
        this.maxRetries = Math.max(0, maxRetries);
        this.initialBackoff = initialBackoff;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.sleeper = sleeper;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Response embed(String model, Integer dimensions, List<String> texts, EmbeddingGateway.Purpose purpose) {
        if (texts.isEmpty()) {
            return new Response(List.of(), dimensions == null ? 0 : dimensions, TokenUsage.NONE, model,
                    RawExchange.synthetic(Map.of(), Map.of(), Map.of()));
        }
        byte[] body = JSON.writeValueAsBytes(VoyageRequests.body(model, dimensions, texts, purpose));
        RawExchange exchange = new RawExchange().withoutMedia();
        try {
            pace(texts.stream().mapToLong(t -> t.length() / 3 + 1).sum());
            JsonNode answer = send(body, exchange);
            List<float[]> vectors = VoyageRequests.vectors(answer, texts.size());
            int size = vectors.isEmpty() ? 0 : vectors.get(0).length;
            Map<String, Object> raw = new LinkedHashMap<>();
            raw.put("model", answer.path("model").asString(model));
            raw.put("count", vectors.size());
            raw.put("dimensions", size);
            return new Response(vectors, size, new TokenUsage(VoyageRequests.totalTokens(answer), null, null, null,
                    null), answer.path("model").asString(model), exchange.asCallResponse(raw));
        } catch (ModelException | IllegalStateException e) {
            throw new VendorFailure(e, exchange.asCallResponse(null));
        }
    }

    private JsonNode send(byte[] body, RawExchange exchange) {
        ModelException last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            RawExchange.Attempt record = exchange.begin(body);
            Duration retryAfter = null;
            try {
                HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(endpoint).timeout(timeout)
                        .header("Authorization", "Bearer " + apiKey).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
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
                if (status / 100 == 3) { // the client never follows a redirect: the key goes only to Voyage's origin
                    String where = response.headers().firstValue("location").map(endpoint::resolve)
                            .filter(t -> t.getHost() != null).map(t -> t.getScheme() + "://" + t.getHost())
                            .orElse("no usable location");
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_REDIRECT_REFUSED", "voyage answered HTTP "
                            + status + " redirecting to " + where + "; not followed (the API key goes only to the "
                            + "vendor's own https host)");
                }
                if (status == 401 || status == 403) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_AUTH_FAILED",
                            "Voyage rejected the API key (HTTP " + status + ")");
                }
                if (status == 429) {
                    last = new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "VENDOR_RATE_LIMITED",
                            "The Voyage rate limit was hit (HTTP 429)");
                    retryAfter = retryAfter(response);
                } else if (status >= 500) {
                    last = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                            "Voyage answered HTTP " + status);
                } else {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED",
                            "Voyage answered HTTP " + status + ": " + errorDetail(response.body()));
                }
            } catch (IOException e) {
                record.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
                last = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                        "The Voyage request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED", "The Voyage request was interrupted");
            }
            if (attempt < maxRetries) {
                try {
                    sleeper.sleep(backoff(attempt, retryAfter));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            }
        }
        throw last;
    }

    /** Exponential backoff with jitter from the initial delay, at least the vendor's Retry-After, at most a minute. */
    Duration backoff(int attempt, Duration retryAfter) {
        long base = initialBackoff.toMillis() << Math.min(attempt, 10);
        long jitter = base == 0 ? 0 : ThreadLocalRandom.current().nextLong(base / 4 + 1);
        Duration delay = Duration.ofMillis(base + jitter);
        if (retryAfter != null && retryAfter.compareTo(delay) > 0) {
            delay = retryAfter;
        }
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    /** Retry-After as seconds or as an HTTP date; null when absent or unreadable. */
    static Duration retryAfter(HttpResponse<?> response) {
        return response.headers().firstValue("retry-after").map(v -> retryAfter(v, java.time.Instant.now()))
                .orElse(null);
    }

    static Duration retryAfter(String value, java.time.Instant now) {
        String v = value.strip();
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(v)));
        } catch (NumberFormatException e) {
            try {
                java.time.Instant at = java.time.ZonedDateTime.parse(v,
                        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration wait = Duration.between(now, at);
                return wait.isNegative() ? Duration.ZERO : wait;
            } catch (java.time.format.DateTimeParseException ignored) {
                return null;
            }
        }
    }

    /**
     * Keeps the estimated input tokens sent within any minute at or below {@code tokensPerMinute} (when it is above
     * 0) by waiting until the oldest requests leave the window; a single request larger than the limit goes out alone.
     */
    private void pace(long tokens) {
        if (tokensPerMinute <= 0) {
            return;
        }
        while (true) {
            long wait;
            synchronized (window) {
                long now = System.currentTimeMillis();
                while (!window.isEmpty() && now - window.peekFirst()[0] >= 60_000) {
                    window.pollFirst();
                }
                long used = window.stream().mapToLong(w -> w[1]).sum();
                if (window.isEmpty() || used + tokens <= tokensPerMinute) {
                    window.addLast(new long[] {now, tokens});
                    return;
                }
                wait = 60_000 - (now - window.peekFirst()[0]);
            }
            try {
                sleeper.sleep(Duration.ofMillis(Math.max(1, wait)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                        "The Voyage request was interrupted");
            }
        }
    }

    private static String errorDetail(byte[] body) {
        try {
            JsonNode node = JSON.readTree(body);
            String detail = node.path("detail").asString("");
            return detail.isEmpty() ? new String(body, java.nio.charset.StandardCharsets.UTF_8) : detail;
        } catch (RuntimeException e) {
            return "";
        }
    }
}
