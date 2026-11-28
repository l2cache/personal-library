package com.personallibrary.model.internal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.personallibrary.model.MediaAttachment;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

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
    /** A non-streamed body above this is stored as its first bytes only; real answers are far smaller. */
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    /** The attempt that is being (or was) made; a stream's body grows while it is read. */
    static final class Attempt {
        private final int number;
        private Integer status;
        private String error;
        private boolean stream;
        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        private Attempt(int number) {
            this.number = number;
        }

        /** The attempt got a complete (buffered) response. */
        void response(int status, byte[] bytes) {
            synchronized (body) {
                this.status = status;
                body.write(bytes, 0, bytes.length);
            }
        }

        /** The attempt got a streamed response; what is read is appended with {@link #received}. */
        void streaming(int status) {
            synchronized (body) {
                this.status = status;
                this.stream = true;
            }
        }

        void received(byte[] bytes, int length) {
            synchronized (body) {
                body.write(bytes, 0, length);
            }
        }

        void failure(String error) {
            synchronized (body) {
                this.error = error;
            }
        }

        byte[] bytes() {
            synchronized (body) {
                return body.toByteArray();
            }
        }

        boolean succeeded() {
            return status != null && status >= 200 && status < 300;
        }

        Map<String, Object> asMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("attempt", number);
            byte[] bytes = bytes();
            synchronized (body) {
                if (status != null) {
                    m.put("status", status);
                    m.put("body", stream ? text(bytes) : body(bytes));
                    if (stream) {
                        m.put("stream", true);
                    }
                }
                if (error != null) {
                    m.put("error", error);
                }
            }
            return m;
        }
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

    RawExchange() {
    }

    /** Names the sources of the attachments that travel with the request. */
    RawExchange withMedia(List<MediaAttachment> attachments) {
        for (MediaAttachment a : attachments) {
            mediaSources.put(a.sha256(), a.source());
        }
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
            current = new VendorRequest(requestBody == null ? null : redactedBody(requestBody));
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
        return last.status != null && last.status == 200 && !last.stream ? last.bytes() : null;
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
            if (last.containsKey("stream")) {
                response.put("stream", true);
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
        if (bytes.length > MAX_BODY_BYTES) {
            return new String(bytes, 0, MAX_BODY_BYTES, StandardCharsets.UTF_8) + " ... (truncated)";
        }
        try {
            return JSON.readValue(bytes, Object.class);
        } catch (RuntimeException e) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** The request body as JSON with base64 media replaced by descriptors; text when it is not JSON. */
    private Object redactedBody(byte[] bytes) {
        try {
            JsonNode tree = JSON.readTree(bytes);
            return JSON.convertValue(redact(tree), Object.class);
        } catch (RuntimeException e) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private JsonNode redact(JsonNode node) {
        if (node instanceof ObjectNode object) {
            // Anthropic: {"type":"base64","media_type":"image/png","data":"..."}
            if (object.path("data").isString() && object.path("media_type").isString()
                    && "base64".equals(object.path("type").asString(""))) {
                return descriptor(object.get("media_type").asString(), object.get("data").asString());
            }
            for (String name : List.copyOf(object.propertyNames())) {
                JsonNode child = object.get(name);
                JsonNode replaced = redact(child);
                if (replaced != child) {
                    object.set(name, replaced);
                }
            }
            return object;
        }
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode child = array.get(i);
                JsonNode replaced = redact(child);
                if (replaced != child) {
                    array.set(i, replaced);
                }
            }
            return array;
        }
        if (node != null && node.isString()) {
            String value = node.asString();
            if (value.startsWith("data:") && value.contains(";base64,")) {
                int comma = value.indexOf(";base64,");
                return descriptor(value.substring(5, comma), value.substring(comma + 8));
            }
        }
        return node;
    }

    private JsonNode descriptor(String mediaType, String base64) {
        ObjectNode d = JSON.createObjectNode();
        d.put("redacted", "media");
        d.put("mediaType", mediaType);
        try {
            byte[] decoded = Base64.getMimeDecoder().decode(base64);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(decoded));
            d.put("bytes", decoded.length);
            d.put("sha256", sha);
            String source = mediaSources.get(sha);
            if (source != null) {
                d.put("source", source);
            }
        } catch (Exception e) {
            d.put("bytes", base64.length());
        }
        return d;
    }
}
