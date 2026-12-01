package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Stopping an answer must stop the vendor's stream: the owner cancels in the UI and tokens must stop. The SDK clients
 * stop a stream by closing the response body (the sync client, Spring AI's disposal of the stream) or by cancelling the
 * call (the async client's future); both must reach the upstream connection through {@link OkHttpNoRedirect}.
 */
class OkHttpNoRedirectTest {

    private HttpServer server;
    private final CountDownLatch disconnected = new CountDownLatch(1);
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    private String serve(boolean streamFirst) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/stream", exchange -> {
            entered.countDown();
            try {
                if (!streamFirst) { // no headers until released: the call is cancelled before the answer starts
                    release.await(30, TimeUnit.SECONDS);
                }
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                byte[] chunk = "data: token\n\n".getBytes(StandardCharsets.UTF_8);
                for (int i = 0; i < 1500; i++) { // up to ~30 s of tokens; a closed client fails a write
                    exchange.getResponseBody().write(chunk);
                    exchange.getResponseBody().flush();
                    Thread.sleep(20);
                }
            } catch (IOException e) {
                disconnected.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.createContext("/finite", exchange -> {
            byte[] body = "one\ntwo\n".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/stream";
    }

    private static Call call(String url) {
        OkHttpClient outer = new OkHttpClient.Builder().addInterceptor(new OkHttpNoRedirect("test")).build();
        return outer.newCall(new Request.Builder().url(url).build());
    }

    @Test
    void cancellingTheOuterCallWhileStreamingClosesTheUpstreamConnection() throws Exception {
        Call call = call(serve(true));
        try (Response response = call.execute()) {
            assertThat(response.body().source().readUtf8Line()).isEqualTo("data: token");
            call.cancel();
            assertThat(disconnected.await(5, TimeUnit.SECONDS)).as("the server saw the connection closed").isTrue();
            assertThatThrownBy(() -> {
                while (response.body().source().readUtf8Line() != null) {
                    // drain what was buffered; the next read fails
                }
            }).isInstanceOf(IOException.class);
        }
    }

    @Test
    void closingTheBodyWhileStreamingClosesTheUpstreamConnection() throws Exception {
        Call call = call(serve(true));
        Response response = call.execute();
        assertThat(response.body().source().readUtf8Line()).isEqualTo("data: token");

        response.close();

        assertThat(disconnected.await(5, TimeUnit.SECONDS)).as("the server saw the connection closed").isTrue();
    }

    @Test
    void cancellingBeforeTheHeadersReturnsPromptly() throws Exception {
        Call call = call(serve(false));
        CountDownLatch failed = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                error.set(e);
                failed.countDown();
            }

            @Override
            public void onResponse(Call c, Response response) {
                response.close();
                failed.countDown();
            }
        });
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue(); // the vendor got the request, sends nothing yet

        long start = System.nanoTime();
        call.cancel();

        assertThat(failed.await(3, TimeUnit.SECONDS)).as("the cancelled call ended").isTrue();
        assertThat(error.get()).isInstanceOf(IOException.class);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(3000);
    }

    @Test
    void theWatchIsGoneAfterTheBodyIsClosedAndAfterItIsExhausted() throws Exception {
        String url = serve(true).replace("/stream", "/finite");
        int before = OkHttpNoRedirect.activeWatches();

        Response closed = call(url).execute();
        assertThat(OkHttpNoRedirect.activeWatches()).isEqualTo(before + 1); // running while the body is open
        closed.close();
        assertThat(OkHttpNoRedirect.activeWatches()).isEqualTo(before);

        Response exhausted = call(url).execute();
        assertThat(OkHttpNoRedirect.activeWatches()).isEqualTo(before + 1);
        assertThat(exhausted.body().source().readUtf8()).isEqualTo("one\ntwo\n"); // read to the end, never closed
        assertThat(OkHttpNoRedirect.activeWatches()).isEqualTo(before);
        exhausted.close();
        assertThat(OkHttpNoRedirect.activeWatches()).isEqualTo(before);
    }
}
