package com.personallibrary.model.internal;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.personallibrary.model.MediaAttachment;

import tools.jackson.databind.json.JsonMapper;

/**
 * What the vendor was actually sent and answered during one logged call, per vendor request and per attempt: the
 * request body as sent, HTTP status and body as received. Headers are never kept (they carry the credentials) and
 * binary media in a request body is replaced by its descriptor (media type, size, SHA-256, source).
 *
 * <p>A call is bound to the HTTP clients in two ways: {@link #CURRENT} for the thread that makes a blocking request,
 * and a registered id carried in the {@link #HEADER} request header for clients that run the request on another thread
 * (streaming); the header is removed before the request leaves.
 *
 * <p>A new vendor request starts when the previous attempt succeeded (HTTP 2xx); an attempt after a failure is a retry
 * of the same vendor request. Stored per vendor request: {@code status} and {@code body} of the last attempt,
 * {@code attemptCount} and the earlier attempts under {@code retried}.
 */
final class RawExchange {

    /** The exchange of the blocking request running on this thread. */
    static final ScopedValue<RawExchange> CURRENT = ScopedValue.newInstance();

    /** Carries the id of a registered exchange to the HTTP interceptor of clients that switch threads. */
    static final String HEADER = "X-PL-Capture";

    private static final Map<String, RawExchange> OPEN = new ConcurrentHashMap<>();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long DEFAULT_MAX_BODY = 16L * 1024 * 1024;
    /** The most bytes kept of one response body or event stream, for every role (property max-body). */
    private static volatile long maxBodyBytes = DEFAULT_MAX_BODY;

    static void configure(long maxBody) {
        maxBodyBytes = maxBody <= 0 ? DEFAULT_MAX_BODY : maxBody;
    }

    /** The most bytes kept of one response body (property max-body). */
    static long bodyCap() {
        return maxBodyBytes;
    }

    /** Registered exchanges; zero when no call is in flight. */
    static int openCount() {
        return OPEN.size();
    }

    /** The attempt that is being (or was) made; a stream's body grows while it is read. */
    static final class Attempt {
        private final int number;
        private final long cap = maxBodyBytes;
        private Integer status;
        private String error;
        private boolean stream;
        /** Complete or cut response (not streamed); shares the caller's array when it fits, no copy. */
        private byte[] whole = new byte[0];
        private long total;
        private final ByteArrayOutputStream streamed = new ByteArrayOutputStream();

        private Attempt(int number) {
            this.number = number;
        }

        /** The attempt got a complete (buffered) response. */
        synchronized void response(int status, byte[] bytes) {
            this.status = status;
            this.total = bytes.length;
            this.whole = bytes.length > cap ? Arrays.copyOf(bytes, (int) cap) : bytes;
        }

        /** The attempt got a streamed response; what is read goes to out(). */
        synchronized void streaming(int status) {
            this.status = status;
            this.stream = true;
        }

        /** Receives the bytes of a stream as they are read; only the first max-body bytes are kept. */
        OutputStream out() {
            return new OutputStream() {
                @Override
                public void write(int b) {
                    write(new byte[] { (byte) b }, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int off, int len) {
                    synchronized (Attempt.this) {
                        long room = cap - streamed.size();
                        if (room > 0) {
                            streamed.write(bytes, off, (int) Math.min(room, len));
                        }
                        total += len;
                    }
                }
            };
        }

        synchronized void failure(String error) {
            this.error = error;
        }

        private synchronized byte[] stored() {
            return stream ? streamed.toByteArray() : whole;
        }

        synchronized boolean succeeded() {
            return status != null && status >= 200 && status < 300;
        }

        synchronized Map<String, Object> asMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("attempt", number);
            byte[] bytes = stored();
            if (status != null) {
                boolean truncated = total > bytes.length;
                m.put("status", status);
                if (truncated) {
                    int end = utf8Boundary(bytes, bytes.length);
                    m.put("body", new String(bytes, 0, end, StandardCharsets.UTF_8));
                    m.put("truncated", true);
                    m.put("originalBytes", total);
                    m.put("storedBytes", end);
                } else {
                    m.put("body", stream ? new String(bytes, StandardCharsets.UTF_8) : body(bytes));
                }
                if (stream) {
                    m.put("stream", true);
                }
            }
            if (error != null) {
                m.put("error", error);
            }
            return m;
        }
    }

    /** The length of the longest prefix of bytes[0..length) that does not end inside a UTF-8 character. */
    static int utf8Boundary(byte[] bytes, int length) {
        int i = length;
        int back = 0;
        while (i > 0 && back < 4 && (bytes[i - 1] & 0xC0) == 0x80) {
            i--;
            back++;
        }
        if (i == 0) {
            return length;
        }
        int lead = bytes[i - 1] & 0xFF;
        int need = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
        return need > back + 1 ? i - 1 : length;
    }

    private static final class VendorRequest {
        final Object requestBody;
        final List<Attempt> attempts = new CopyOnWriteArrayList<>();

        VendorRequest(Object requestBody) {
            this.requestBody = requestBody;
        }
    }

    private final String id = UUID.randomUUID().toString();
    private final List<VendorRequest> requests = new CopyOnWriteArrayList<>();
    /** SHA-256 of an attachment's bytes to its source, so a redacted media part names where it came from. */
    private final Map<String, String> mediaSources = new ConcurrentHashMap<>();
    /** Decision requests carry text only; their bodies are not scanned for media. */
    private boolean media = true;

    RawExchange() {
    }

    /** Names the sources of the attachments that travel with the request. */
    RawExchange withMedia(List<MediaAttachment> attachments) {
        for (MediaAttachment a : attachments) {
            mediaSources.put(a.sha256(), a.source());
        }
        return this;
    }

    /** For roles whose requests cannot contain media: bodies are stored as they are. */
    RawExchange withoutMedia() {
        this.media = false;
        return this;
    }

    /** Registers the exchange so that the {@link #HEADER} id finds it from any thread; close it when done. */
    RawExchange open() {
        OPEN.put(id, this);
        return this;
    }

    void close() {
        OPEN.remove(id);
    }

    String id() {
        return id;
    }

    static RawExchange find(String id) {
        return id == null ? null : OPEN.get(id);
    }

    /** The exchange a request belongs to: the registered id from the header, else the thread's. */
    static RawExchange forRequest(String headerId) {
        RawExchange byHeader = find(headerId);
        if (byHeader != null) {
            return byHeader;
        }
        return CURRENT.isBound() ? CURRENT.get() : null;
    }

    /** Starts an attempt; {@code requestBody} is the JSON as sent (null when there is none). */
    synchronized Attempt begin(byte[] requestBody) {
        VendorRequest current = requests.isEmpty() ? null : requests.get(requests.size() - 1);
        boolean retry = current != null && !current.attempts.isEmpty()
                && !current.attempts.get(current.attempts.size() - 1).succeeded();
        if (!retry) {
            current = new VendorRequest(requestBody == null ? null : requestBody(requestBody));
            requests.add(current);
        }
        Attempt attempt = new Attempt(current.attempts.size() + 1);
        current.attempts.add(attempt);
        return attempt;
    }

    boolean isEmpty() {
        return requests.isEmpty();
    }

    /** The body of the last attempt when it got an HTTP 200 (not streamed), otherwise null. */
    byte[] successBody() {
        if (requests.isEmpty()) {
            return null;
        }
        List<Attempt> attempts = requests.get(requests.size() - 1).attempts;
        Attempt last = attempts.get(attempts.size() - 1);
        return last.status != null && last.status == 200 && !last.stream && last.total == last.whole.length
                ? last.whole : null;
    }

    /** The last vendor request as stored in {@code llm_call.response} of a call with one vendor request. */
    Map<String, Object> asResponse() {
        return requests.isEmpty() ? new LinkedHashMap<>() : describe(requests.get(requests.size() - 1));
    }

    /** Every vendor request of the call in order, each as {@link #asResponse()} describes one. */
    List<Map<String, Object>> exchanges() {
        List<Map<String, Object>> all = new ArrayList<>();
        for (VendorRequest r : requests) {
            all.add(describe(r));
        }
        return all;
    }

    /** The request bodies as sent (media redacted), aligned with {@link #exchanges()}. */
    List<Object> requestBodies() {
        List<Object> bodies = new ArrayList<>();
        for (VendorRequest r : requests) {
            bodies.add(r.requestBody);
        }
        return bodies;
    }

    /**
     * The stored form for calls that may have several vendor requests: {@code exchanges}, {@code mapped} (the typed
     * view the application built) and {@code vendorRequests}, which the call log moves into {@code request}.
     */
    Map<String, Object> asCallResponse(Map<String, Object> mapped) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("exchanges", exchanges());
        if (mapped != null && !mapped.isEmpty()) {
            response.put("mapped", mapped);
        }
        response.put(LlmCallEntry.VENDOR_REQUESTS, requestBodies());
        return response;
    }

    /**
     * The stored form for the stub vendor, which makes no HTTP request: a synthetic exchange marked {@code stub}, so
     * rows of every vendor have the same keys.
     */
    static Map<String, Object> synthetic(Object requestBody, Map<String, Object> body, Map<String, Object> mapped) {
        Map<String, Object> exchange = new LinkedHashMap<>();
        exchange.put("stub", true);
        exchange.put("attemptCount", 1);
        exchange.put("status", 200);
        exchange.put("body", body);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("exchanges", List.of(exchange));
        response.put("mapped", mapped);
        response.put(LlmCallEntry.VENDOR_REQUESTS, List.of(requestBody));
        return response;
    }

    private static Map<String, Object> describe(VendorRequest r) {
        Map<String, Object> response = new LinkedHashMap<>();
        List<Map<String, Object>> attempts = new ArrayList<>();
        for (Attempt a : r.attempts) {
            attempts.add(a.asMap());
        }
        Map<String, Object> last = attempts.get(attempts.size() - 1);
        response.put("attemptCount", attempts.size());
        if (last.containsKey("status")) {
            response.put("status", last.get("status"));
            response.put("body", last.get("body"));
            for (String key : List.of("stream", "truncated", "originalBytes", "storedBytes")) {
                if (last.containsKey(key)) {
                    response.put(key, last.get(key));
                }
            }
        }
        if (last.containsKey("error")) {
            response.put("error", last.get("error"));
        }
        if (attempts.size() > 1) {
            response.put("retried", new ArrayList<>(attempts.subList(0, attempts.size() - 1)));
        }
        return response;
    }

    // ----- bodies

    /** The body as JSON when it is JSON, otherwise as text. */
    private static Object body(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return JSON.readValue(bytes, Object.class);
        } catch (RuntimeException e) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** The request body as sent: media replaced by descriptors (fail closed), or as it is where none can occur. */
    private Object requestBody(byte[] bytes) {
        return media ? new MediaRedactor(mediaSources).redact(bytes) : body(bytes);
    }
}
