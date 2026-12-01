package com.personallibrary.model.internal;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * The OkHttp interceptor of the OpenAI and Anthropic SDK clients that makes them refuse every redirect: a key goes only
 * to its vendor's own origin. OkHttp follows redirects inside the client (after the application interceptors), strips
 * only {@code Authorization} on another host and not {@code x-api-key}, and the Spring AI builders offer no setting for
 * it. So this interceptor sends the request itself through a client with {@code followRedirects(false)} and
 * {@code followSslRedirects(false)}, built from the same timeouts as the calling client (connection pool, dispatcher
 * threads and the connection settings are those of OkHttp's defaults, as in the Spring AI builders), and turns a 3xx
 * into a {@link ModelException} {@code VENDOR_REDIRECT_REFUSED} that names the vendor, the status and the target's scheme
 * and host, never the path, the query or the key. It must be added as the last interceptor, after the capture.
 */
final class OkHttpNoRedirect implements Interceptor {

    /** Shares the connection pool and dispatcher of every derived client. */
    private static final OkHttpClient BASE = new OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).retryOnConnectionFailure(true).pingInterval(java.time.Duration.ofMinutes(1))
            .build();

    private final String vendor;

    OkHttpNoRedirect(String vendor) {
        this.vendor = vendor;
    }

    /** Watches the outer calls: a cancel of the outer call (the async SDK client's future cancel) cancels the inner one. */
    private static final java.util.concurrent.ScheduledExecutorService WATCHER = java.util.concurrent.Executors
            .newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "pl-okhttp-cancel-watch");
                thread.setDaemon(true);
                return thread;
            });
    private static final long WATCH_MILLIS = 20;

    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE = new java.util.concurrent.atomic.AtomicInteger();

    /** Watches in force (tests only): every call's watch must be gone once its body is closed or exhausted. */
    static int activeWatches() {
        return ACTIVE.get();
    }

    /** A scheduled check that ends exactly once. */
    private static final class Watch {
        private final java.util.concurrent.ScheduledFuture<?> task;
        private final java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();

        Watch(Runnable check) {
            ACTIVE.incrementAndGet();
            this.task = WATCHER.scheduleWithFixedDelay(check, WATCH_MILLIS, WATCH_MILLIS, TimeUnit.MILLISECONDS);
        }

        void stop() {
            if (stopped.compareAndSet(false, true)) {
                task.cancel(false);
                ACTIVE.decrementAndGet();
            }
        }
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        Call outer = chain.call();
        OkHttpClient client = BASE.newBuilder()
                .connectTimeout(chain.connectTimeoutMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(chain.readTimeoutMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(chain.writeTimeoutMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(outer.timeout().timeoutNanos(), TimeUnit.NANOSECONDS).build();
        if (outer.isCanceled()) {
            throw new IOException("Canceled");
        }
        Call inner = client.newCall(request);
        // Whoever stops an answer cancels the outer call (async client) or closes the response body (the sync client
        // and Spring AI's stream disposal); the body close reaches the inner response directly, the cancel is relayed.
        Watch watch = new Watch(() -> {
            if (outer.isCanceled()) {
                inner.cancel();
            }
        });
        Response response;
        try {
            response = inner.execute();
        } catch (IOException | RuntimeException e) {
            watch.stop();
            throw e;
        }
        if (response.code() / 100 == 3) {
            watch.stop();
            String location = response.header("Location");
            int code = response.code();
            response.close();
            throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_REDIRECT_REFUSED", vendor + " answered HTTP "
                    + code + " redirecting " + where(request, location)
                    + "; not followed (the API key goes only to the vendor's own https host)");
        }
        if (outer.isCanceled()) {
            watch.stop();
            response.close();
            throw new IOException("Canceled");
        }
        ResponseBody body = response.body();
        if (body == null) {
            watch.stop();
            return response;
        }
        okio.BufferedSource source = okio.Okio.buffer(new okio.ForwardingSource(body.source()) {
            @Override
            public long read(okio.Buffer sink, long byteCount) throws IOException {
                long read = super.read(sink, byteCount);
                if (read == -1) { // exhausted: nothing left to cancel, even when the body is never closed
                    watch.stop();
                }
                return read;
            }

            @Override
            public void close() throws IOException {
                watch.stop();
                super.close();
            }
        });
        return response.newBuilder().body(new ResponseBody() {
            @Override
            public okhttp3.MediaType contentType() {
                return body.contentType();
            }

            @Override
            public long contentLength() {
                return body.contentLength();
            }

            @Override
            public okio.BufferedSource source() {
                return source;
            }
        }).build();
    }

    private static String where(Request request, String location) {
        okhttp3.HttpUrl target = location == null ? null : request.url().resolve(location);
        return target == null ? "to no usable location" : "to " + target.scheme() + "://" + target.host();
    }
}
