package com.personallibrary.model.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import tools.jackson.databind.json.JsonMapper;

/**
 * What the vendor actually answered to one vendor request, attempt by attempt: HTTP status and body as received.
 * Headers are never kept (they carry the credentials). The exchange is bound to the thread that makes the request
 * ({@link #CURRENT}), so concurrent requests cannot see each other's bytes.
 */
final class RawExchange {

    /** The exchange of the request running on this thread, set by the vendor around the Spring AI call. */
    static final ScopedValue<RawExchange> CURRENT = ScopedValue.newInstance();

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** A body above this is stored as its first bytes only; decision answers are far smaller. */
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private final List<Map<String, Object>> attempts = new CopyOnWriteArrayList<>();
    private volatile byte[] lastBody;
    private volatile int lastStatus;

    /** One attempt that got an HTTP response. */
    void record(int status, byte[] body) {
        lastBody = body;
        lastStatus = status;
        Map<String, Object> attempt = new LinkedHashMap<>();
        attempt.put("attempt", attempts.size() + 1);
        attempt.put("status", status);
        attempt.put("body", body(body));
        attempts.add(attempt);
    }

    /** One attempt that got no HTTP response (connection failure, timeout). */
    void recordFailure(String error) {
        Map<String, Object> attempt = new LinkedHashMap<>();
        attempt.put("attempt", attempts.size() + 1);
        attempt.put("error", error);
        attempts.add(attempt);
    }

    /** The body of the last attempt when it got an HTTP 200, otherwise null. */
    byte[] successBody() {
        return lastStatus == 200 && !attempts.isEmpty() && attempts.get(attempts.size() - 1).containsKey("status")
                ? lastBody : null;
    }

    boolean isEmpty() {
        return attempts.isEmpty();
    }

    int attemptCount() {
        return attempts.size();
    }

    /**
     * The exchange as stored in {@code llm_call.response}: the final attempt's {@code status} and {@code body} as
     * received, {@code attemptCount}, and the earlier attempts under {@code retried}.
     */
    Map<String, Object> asResponse() {
        List<Map<String, Object>> all = new ArrayList<>(attempts);
        Map<String, Object> response = new LinkedHashMap<>();
        if (all.isEmpty()) {
            return response;
        }
        Map<String, Object> last = all.get(all.size() - 1);
        response.put("attemptCount", all.size());
        if (last.containsKey("status")) {
            response.put("status", last.get("status"));
            response.put("body", last.get("body"));
        } else {
            response.put("error", last.get("error"));
        }
        if (all.size() > 1) {
            response.put("retried", new ArrayList<>(all.subList(0, all.size() - 1)));
        }
        return response;
    }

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
}
