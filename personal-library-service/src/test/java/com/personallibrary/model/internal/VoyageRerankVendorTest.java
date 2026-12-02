package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.personallibrary.model.ModelException;
import com.sun.net.httpserver.HttpServer;

/** The Voyage rerank adapter against a local HTTP server: request shape, scores by index, retry, timeout, redirect. */
class VoyageRerankVendorTest {

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> authorization = new CopyOnWriteArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final List<Long> arrivals = new CopyOnWriteArrayList<>();
    private volatile String retryAfter;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static final String TWO_SCORES = "{\"object\":\"list\",\"model\":\"rerank-2.5\",\"data\":["
            + "{\"index\":1,\"relevance_score\":0.91},{\"index\":0,\"relevance_score\":0.12}],"
            + "\"usage\":{\"total_tokens\":321}}";

    /** Answers {@code statuses[n]} to call n (the last one repeats); 200 answers {@code ok}; waits {@code delayMillis}. */
    private String serve(String ok, long delayMillis, int... statuses) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/rerank", exchange -> {
            int n = calls.getAndIncrement();
            arrivals.add(System.nanoTime());
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            int status = statuses[Math.min(n, statuses.length - 1)];
            if (status == 307) {
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
                exchange.sendResponseHeaders(307, -1);
                exchange.close();
                return;
            }
            byte[] bytes = (status == 200 ? ok : "{\"detail\":\"nope\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (status == 429 && retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
            }
            try {
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (IOException ignored) {
                // the client gave up (timeout test)
            }
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static VoyageRerankVendor vendor(String url) {
        return new VoyageRerankVendor("secret-key", url, Duration.ofSeconds(5));
    }

    @Test
    void sendsTheQueryAndTheDocumentsAndReadsTheScoresByIndex() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 200));

        RerankVendor.Response response = vendor.rerank("rerank-2.5", "what is x?", List.of("first", "second"), null);

        assertThat(response.scores()).containsExactly(0.12, 0.91);
        assertThat(response.usage().input()).isEqualTo(321);
        assertThat(response.answeringModel()).isEqualTo("rerank-2.5");
        assertThat(bodies.get(0)).contains("\"query\":\"what is x?\"").contains("\"documents\":[\"first\",\"second\"]")
                .contains("\"model\":\"rerank-2.5\"").contains("\"truncation\":false");
        assertThat(authorization).containsOnly("Bearer secret-key");
    }

    @Test
    void aRateLimitOrServerErrorIsRepeatedOnce() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 429, 200));

        assertThat(vendor.rerank("rerank-2.5", "q", List.of("a", "b"), null).scores()).hasSize(2);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRetryAfterOfTheVendorIsWaitedForWhenTheDeadlineAllowsIt() throws Exception {
        retryAfter = "1";
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 429, 200));

        assertThat(vendor.rerank("rerank-2.5", "q", List.of("a", "b"), Duration.ofSeconds(5)).scores()).hasSize(2);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(Duration.ofNanos(arrivals.get(1) - arrivals.get(0))).isGreaterThanOrEqualTo(Duration.ofMillis(950));
    }

    @Test
    void aRetryAfterBeyondTheDeadlineIsNotWaitedForAndTheCallFailsAtOnce() throws Exception {
        retryAfter = "30";
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 429, 200));
        long started = System.nanoTime();

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), Duration.ofSeconds(2)))
                .isInstanceOf(VendorFailure.class).extracting(e -> ((VendorFailure) e).original())
                .isInstanceOfSatisfying(ModelException.class, e -> assertThat(e.code()).isEqualTo("VENDOR_RATE_LIMITED"));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void aFailureThatPersistsEndsAfterTwoAttempts() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 503));

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).hasMessageContaining("503");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRejectedKeyIsNotRepeated() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 401));

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).extracting(e -> ((VendorFailure) e).original())
                .isInstanceOfSatisfying(ModelException.class, e -> assertThat(e.code()).isEqualTo("VENDOR_AUTH_FAILED"));
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aRequestTheVendorRejectsIsFinal() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 400));

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).hasMessageContaining("nope");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aSlowVendorEndsAtTheCallersTimeout() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 3000, 200));

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), Duration.ofMillis(300)))
                .isInstanceOf(VendorFailure.class).extracting(e -> ((VendorFailure) e).original())
                .isInstanceOfSatisfying(ModelException.class, e -> assertThat(e.code()).isEqualTo("MODEL_CALL_TIMEOUT"));
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aRedirectIsNeverFollowed() throws Exception {
        VoyageRerankVendor vendor = vendor(serve(TWO_SCORES, 0, 307));

        assertThatThrownBy(() -> vendor.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).extracting(e -> ((VendorFailure) e).original())
                .isInstanceOfSatisfying(ModelException.class,
                        e -> assertThat(e.code()).isEqualTo("VENDOR_REDIRECT_REFUSED"));
    }

    @Test
    void anAnswerThatMissesADocumentOrRepeatsOneIsRefused() throws Exception {
        VoyageRerankVendor missing = vendor(serve("{\"data\":[{\"index\":0,\"relevance_score\":0.5}]}", 0, 200));
        assertThatThrownBy(() -> missing.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).hasMessageContaining("1 scores for 2 documents");
        server.stop(0);

        VoyageRerankVendor repeated = vendor(serve(
                "{\"data\":[{\"index\":0,\"relevance_score\":0.5},{\"index\":0,\"relevance_score\":0.4}]}", 0, 200));
        assertThatThrownBy(() -> repeated.rerank("rerank-2.5", "q", List.of("a", "b"), null))
                .isInstanceOf(VendorFailure.class).hasMessageContaining("unusable score");
    }
}
