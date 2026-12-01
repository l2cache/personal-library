package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Voyage reranker client against a local server, and the pair cache around any reranker. */
class RerankTest {

    @TempDir
    Path out;

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(s -> s.stop(0));
    }

    private HttpServer server(java.util.function.BiConsumer<com.sun.net.httpserver.HttpExchange, String> handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            handler.accept(exchange, body);
            exchange.close();
        });
        server.start();
        servers.add(server);
        return server;
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void sendsTheQueryDocumentsAndModelWithTheKeyAndReadsTheScoresByIndex() throws Exception {
        AtomicReference<String> bodySeen = new AtomicReference<>();
        AtomicReference<String> authSeen = new AtomicReference<>();
        AtomicReference<String> pathSeen = new AtomicReference<>();
        HttpServer server = server((exchange, body) -> {
            bodySeen.set(body);
            authSeen.set(exchange.getRequestHeaders().getFirst("Authorization"));
            pathSeen.set(exchange.getRequestURI().getPath());
            respond(exchange, 200, "{\"object\":\"list\",\"data\":[{\"index\":1,\"relevance_score\":0.9},{\"index\":0,\"relevance_score\":0.1}],"
                    + "\"model\":\"rerank-2.5\",\"usage\":{\"total_tokens\":321}}");
        });

        Rerank.Answer answer = new Rerank.Voyage(url(server), "test-key", "rerank-2.5", 1).rerank("the question", List.of("doc a", "doc b"));

        assertThat(pathSeen.get()).isEqualTo("/v1/rerank");
        assertThat(authSeen.get()).isEqualTo("Bearer test-key");
        assertThat(Json.tree(bodySeen.get()).get("query").asString()).isEqualTo("the question");
        assertThat(Json.tree(bodySeen.get()).get("model").asString()).isEqualTo("rerank-2.5");
        assertThat(Json.tree(bodySeen.get()).get("documents")).hasSize(2);
        assertThat(Json.tree(bodySeen.get()).get("truncation").asBoolean(true)).isFalse();
        assertThat(answer.scores()).containsExactly(0.1, 0.9);
        assertThat(answer.tokens()).isEqualTo(321);
    }

    @Test
    void aRateLimitIsRetriedAndAServerErrorToo() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = server((exchange, body) -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                respond(exchange, 429, "{}");
            } else if (n == 2) {
                respond(exchange, 503, "{}");
            } else {
                respond(exchange, 200, "{\"data\":[{\"index\":0,\"relevance_score\":0.5}],\"usage\":{\"total_tokens\":5}}");
            }
        });

        Rerank.Answer answer = new Rerank.Voyage(url(server), "k", "rerank-2.5", 1).rerank("q", List.of("d"));

        assertThat(calls.get()).isEqualTo(3);
        assertThat(answer.scores()).containsExactly(0.5);
    }

    @Test
    void aClientErrorIsFinalAndDoesNotEchoTheBody() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = server((exchange, body) -> {
            calls.incrementAndGet();
            respond(exchange, 400, "{\"detail\":\"echo of the secret input\"}");
        });

        assertThatThrownBy(() -> new Rerank.Voyage(url(server), "k", "rerank-2.5", 1).rerank("q", List.of("d")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("400").hasMessageNotContaining("secret");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aRedirectIsNeverFollowedSoTheKeyStaysWithItsHost() throws Exception {
        AtomicInteger elsewhere = new AtomicInteger();
        HttpServer other = server((exchange, body) -> {
            elsewhere.incrementAndGet();
            respond(exchange, 200, "{}");
        });
        HttpServer first = server((exchange, body) -> {
            exchange.getResponseHeaders().add("Location", url(other) + "/v1/rerank");
            respond(exchange, 307, "");
        });

        assertThatThrownBy(() -> new Rerank.Voyage(url(first), "k", "rerank-2.5", 1).rerank("q", List.of("d")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("307");
        assertThat(elsewhere.get()).isZero();
    }

    @Test
    void aMissingScoreIsAnErrorNotAZero() throws Exception {
        HttpServer server = server((exchange, body) -> respond(exchange, 200,
                "{\"data\":[{\"index\":0,\"relevance_score\":0.5}],\"usage\":{\"total_tokens\":5}}"));
        assertThatThrownBy(() -> new Rerank.Voyage(url(server), "k", "rerank-2.5", 1).rerank("q", List.of("a", "b")))
                .hasMessageContaining("without a score");
    }

    @Test
    void scoresAreCachedPerPairAndOnlyMissingDocumentsAreSent() {
        List<List<String>> sent = new ArrayList<>();
        Rerank.Backend backend = (query, documents) -> {
            sent.add(documents);
            double[] scores = new double[documents.size()];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = documents.get(i).length();
            }
            return new Rerank.Answer(scores, 100, 7);
        };
        Ledger ledger = new Ledger();
        Rerank rerank = new Rerank(backend, new FileCache(out), ledger, new Budget(0), new EvalConfig(), "rerank-2.5");

        Rerank.Scores first = rerank.scores("rerank", "q", List.of("aa", "bbb"));
        Rerank.Scores second = rerank.scores("rerank", "q", List.of("bbb", "aa", "c"));
        Rerank.Scores again = rerank.scores("rerank", "q", List.of("aa", "bbb"));
        rerank.scores("rerank", "another question", List.of("aa"));

        assertThat(first.scores()).containsExactly(2, 3);
        assertThat(second.scores()).containsExactly(3, 2, 1);
        assertThat(again.scores()).containsExactly(2, 3);
        assertThat(sent).containsExactly(List.of("aa", "bbb"), List.of("c"), List.of("aa"));
        assertThat(ledger.phase("rerank").calls.get()).isEqualTo(4);
        assertThat(ledger.phase("rerank").cached.get()).isEqualTo(4);
        assertThat(ledger.phase("rerank").usdPaidNow()).isGreaterThan(0);
        assertThat(first.callMillis()).isEqualTo(7);
    }

    @Test
    void theSpendCapStopsARerankCall() {
        Rerank.Backend backend = (query, documents) -> new Rerank.Answer(new double[documents.size()], 100, 1);
        Rerank rerank = new Rerank(backend, new FileCache(out), new Ledger(), new Budget(0.000001), new EvalConfig(), "rerank-2.5");
        assertThatThrownBy(() -> rerank.scores("rerank", "q", List.of("a long enough document ".repeat(200)))).isInstanceOf(SpendCapReached.class);
    }
}
