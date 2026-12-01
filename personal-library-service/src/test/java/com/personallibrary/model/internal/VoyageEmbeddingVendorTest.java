package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.personallibrary.model.EmbeddingGateway.Purpose;
import com.personallibrary.model.ModelException;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The Voyage adapter against a local HTTP server: request shape, ordering, retries and backoff. */
class VoyageEmbeddingVendorTest {

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> authorization = new CopyOnWriteArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** The server answers {@code statuses[n]} to call n (the last one repeats); 200 answers two vectors. */
    private String serve(int... statuses) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            int n = calls.getAndIncrement();
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
            int status = statuses[Math.min(n, statuses.length - 1)];
            String answer = status == 200
                    ? "{\"model\":\"voyage-4\",\"data\":[{\"index\":1,\"embedding\":[0.5,0.5,0.0]},"
                            + "{\"index\":0,\"embedding\":[1.0,0.0,0.0]}],\"usage\":{\"total_tokens\":17}}"
                    : "{\"detail\":\"nope\"}";
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (status == 429) {
                exchange.getResponseHeaders().add("Retry-After", "3");
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private VoyageEmbeddingVendor vendor(String url, List<Duration> slept, int retries) {
        return new VoyageEmbeddingVendor("secret-key", url, Duration.ofSeconds(5), retries, Duration.ofSeconds(1),
                slept::add);
    }

    @Test
    void documentsAndQueriesAreMarkedAndVectorsFollowTheInputOrder() throws Exception {
        VoyageEmbeddingVendor vendor = vendor(serve(200), new ArrayList<>(), 3);

        var response = vendor.embed("voyage-4", 1024, List.of("first", "second"), Purpose.DOCUMENT);
        vendor.embed("voyage-4", null, List.of("first", "second"), Purpose.QUERY);

        assertThat(response.vectors().get(0)).containsExactly(1.0f, 0.0f, 0.0f);
        assertThat(response.vectors().get(1)).containsExactly(0.5f, 0.5f, 0.0f);
        assertThat(response.usage().input()).isEqualTo(17);
        assertThat(bodies.get(0)).contains("\"input_type\":\"document\"").contains("\"model\":\"voyage-4\"")
                .contains("\"output_dimension\":1024").contains("\"truncation\":false");
        assertThat(bodies.get(1)).contains("\"input_type\":\"query\"").doesNotContain("output_dimension");
        assertThat(authorization).containsOnly("Bearer secret-key");
    }

    @Test
    void aRateLimitIsRetriedWithBackoffThatHonoursRetryAfter() throws Exception {
        List<Duration> slept = new ArrayList<>();
        VoyageEmbeddingVendor vendor = vendor(serve(429, 429, 200), slept, 5);

        var response = vendor.embed("voyage-4", null, List.of("a", "b"), Purpose.DOCUMENT);

        assertThat(response.vectors()).hasSize(2);
        assertThat(calls.get()).isEqualTo(3);
        assertThat(slept).hasSize(2).allSatisfy(d -> assertThat(d).isGreaterThanOrEqualTo(Duration.ofSeconds(3)));
    }

    @Test
    void aServerErrorIsRetriedAndAnExhaustedRateLimitIsReported() throws Exception {
        VoyageEmbeddingVendor vendor = vendor(serve(503, 200), new ArrayList<>(), 2);
        assertThat(vendor.embed("voyage-4", null, List.of("a", "b"), Purpose.DOCUMENT).vectors()).hasSize(2);

        calls.set(0);
        server.stop(0);
        VoyageEmbeddingVendor limited = vendor(serve(429), new ArrayList<>(), 2);
        assertThatThrownBy(() -> limited.embed("voyage-4", null, List.of("a"), Purpose.DOCUMENT))
                .hasRootCauseInstanceOf(ModelException.class).rootCause().hasMessageContaining("rate limit");
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void aWrongKeyOrABadRequestIsNotRetried() throws Exception {
        VoyageEmbeddingVendor vendor = vendor(serve(401), new ArrayList<>(), 5);
        assertThatThrownBy(() -> vendor.embed("voyage-4", null, List.of("a"), Purpose.DOCUMENT))
                .rootCause().hasMessageContaining("API key");
        assertThat(calls.get()).isEqualTo(1);

        calls.set(0);
        server.stop(0);
        VoyageEmbeddingVendor bad = vendor(serve(400), new ArrayList<>(), 5);
        assertThatThrownBy(() -> bad.embed("voyage-4", null, List.of("a"), Purpose.DOCUMENT)).rootCause()
                .hasMessageContaining("400");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void backoffGrowsIsCappedAndNeverBelowRetryAfter() {
        VoyageEmbeddingVendor vendor = vendor("http://127.0.0.1:1", new ArrayList<>(), 5);
        assertThat(vendor.backoff(0, null)).isBetween(Duration.ofSeconds(1), Duration.ofMillis(1250));
        assertThat(vendor.backoff(3, null)).isBetween(Duration.ofSeconds(8), Duration.ofSeconds(10));
        assertThat(vendor.backoff(0, Duration.ofSeconds(30))).isEqualTo(Duration.ofSeconds(30));
        assertThat(vendor.backoff(20, null)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void aSuccessWithABodyThatIsNotJsonIsAModelExceptionNotACrash() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            byte[] bytes = "<html>gateway</html>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        VoyageEmbeddingVendor vendor = vendor("http://127.0.0.1:" + server.getAddress().getPort(), new ArrayList<>(), 1);
        assertThatThrownBy(() -> vendor.embed("voyage-4", null, List.of("a"), Purpose.DOCUMENT))
                .isInstanceOf(RuntimeException.class).hasStackTraceContaining("not JSON");
    }

    @Test
    void retryAfterIsReadAsSecondsOrAsAnHttpDate() {
        java.time.Instant now = java.time.Instant.parse("2026-11-28T10:00:00Z");
        assertThat(VoyageEmbeddingVendor.retryAfter("7", now)).isEqualTo(Duration.ofSeconds(7));
        assertThat(VoyageEmbeddingVendor.retryAfter("Sat, 28 Nov 2026 10:00:45 GMT", now))
                .isEqualTo(Duration.ofSeconds(45));
        assertThat(VoyageEmbeddingVendor.retryAfter("Sat, 28 Nov 2026 09:00:00 GMT", now)).isEqualTo(Duration.ZERO);
        assertThat(VoyageEmbeddingVendor.retryAfter("soon", now)).isNull();
    }

    @Test
    void requestsAreSpacedToStayUnderTheConfiguredTokensPerMinute() throws Exception {
        List<Duration> slept = new ArrayList<>();
        String url = serve(200);
        VoyageEmbeddingVendor paced = new VoyageEmbeddingVendor("k", url, Duration.ofSeconds(5), 1,
                Duration.ofSeconds(1), d -> { slept.add(d); throw new InterruptedException(); }, 10);
        paced.embed("voyage-4", null, List.of("x".repeat(15), "y".repeat(15)), Purpose.DOCUMENT); // ~12 tokens > 10: alone
        assertThat(slept).isEmpty();
        // the window is full: the second request waits (the test sleeper interrupts the wait)
        assertThatThrownBy(() -> paced.embed("voyage-4", null, List.of("a", "b"), Purpose.DOCUMENT))
                .hasMessageContaining("interrupted");
        assertThat(slept).hasSize(1).allSatisfy(d -> assertThat(d).isBetween(Duration.ofSeconds(50), Duration.ofSeconds(60)));
        Thread.interrupted();
    }

    @Test
    void aRedirectIsRefusedAndNeverFollowedWithTheKey() throws IOException {
        com.personallibrary.model.decision.MockVendorServer other = new com.personallibrary.model.decision.MockVendorServer();
        try {
            other.respondWith(r -> com.personallibrary.model.decision.MockVendorServer.Reply.json("{}"));
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/embeddings", exchange -> {
                calls.incrementAndGet();
                exchange.getResponseHeaders().add("Location", other.baseUrl() + "/secret/path");
                exchange.sendResponseHeaders(307, -1);
                exchange.close();
            });
            server.start();
            VoyageEmbeddingVendor vendor = new VoyageEmbeddingVendor("secret-key",
                    "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5), 2,
                    Duration.ofSeconds(1), d -> { }, 10);

            assertThatThrownBy(() -> vendor.embed("voyage-4", 3, List.of("a"), Purpose.DOCUMENT))
                    .isInstanceOf(VendorFailure.class).satisfies(e -> {
                        assertThat(((ModelException) e.getCause()).code()).isEqualTo("VENDOR_REDIRECT_REFUSED");
                        assertThat(e.getMessage()).contains("HTTP 307").contains("http://127.0.0.1")
                                .doesNotContain("secret");
                    });
            assertThat(calls.get()).isEqualTo(1);
            assertThat(other.requests()).isEmpty();
        } finally {
            other.close();
        }
    }
}
