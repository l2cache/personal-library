package com.personallibrary.model.decision;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A local HTTP server standing in for a vendor in wire-contract tests. Every request is recorded; the handler decides
 * the answer, so a test can script 429, 529, 401 and so on.
 */
public final class MockVendorServer implements AutoCloseable {

    /** A request as the vendor would have seen it. */
    public record Recorded(String method, String path, Map<String, List<String>> headers, String body) {
        public String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .flatMap(e -> e.getValue().stream()).findFirst().orElse(null);
        }
    }

    /** What the mock answers. */
    public record Reply(int status, String body, Map<String, String> headers, long delayMillis, String contentType,
            Integer declaredLength) {

        public Reply(int status, String body, Map<String, String> headers) {
            this(status, body, headers, 0, "application/json", null);
        }

        public static Reply json(String body) {
            return new Reply(200, body, Map.of());
        }

        public static Reply status(int status, String body) {
            return new Reply(status, body, Map.of());
        }

        public static Reply status(int status, String body, Map<String, String> headers) {
            return new Reply(status, body, headers);
        }

        /** The same reply, sent after {@code millis} milliseconds. */
        public Reply after(long millis) {
            return new Reply(status, body, headers, millis, contentType, declaredLength);
        }

        /** A server-sent events reply. */
        public static Reply sse(String body) {
            return new Reply(200, body, Map.of(), 0, "text/event-stream", null);
        }

        /** The same reply, but the connection ends after the body although more was announced (a cut stream). */
        public Reply cutShort() {
            return new Reply(status, body, headers, delayMillis, contentType, body.length() + 4096);
        }
    }

    private final HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Recorded, Reply> handler = r -> Reply.status(500, "{}");

    public MockVendorServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::handle);
        // Concurrent handlers: a slow reply must not hold up the other requests of a test.
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void respondWith(Function<Recorded, Reply> handler) {
        this.handler = handler;
    }

    /** Answers the given replies in order, repeating the last one. */
    public void respondInOrder(Reply... replies) {
        List<Reply> queue = new ArrayList<>(List.of(replies));
        this.handler = r -> {
            synchronized (queue) {
                return queue.size() > 1 ? queue.remove(0) : queue.get(0);
            }
        };
    }

    public List<Recorded> requests() {
        return requests;
    }

    private void handle(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        Recorded recorded = new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                Map.copyOf(exchange.getRequestHeaders()), new String(body, StandardCharsets.UTF_8));
        requests.add(recorded);
        Reply reply = handler.apply(recorded);
        if (reply.delayMillis() > 0) {
            try {
                Thread.sleep(reply.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
        reply.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
        exchange.getResponseHeaders().add("Content-Type", reply.contentType());
        try {
            exchange.sendResponseHeaders(reply.status(), reply.declaredLength() != null ? reply.declaredLength()
                    : out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                exchange.getResponseBody().write(out);
                exchange.getResponseBody().flush();
            }
        } catch (IOException e) {
            // the client gave up (a timeout test): nothing to answer
        } finally {
            exchange.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
