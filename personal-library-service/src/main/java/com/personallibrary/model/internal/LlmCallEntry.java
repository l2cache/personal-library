package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;
import com.personallibrary.shared.UuidV7;

/**
 * One row of the call log under construction. {@code mode}: ONLINE, STREAM, BATCH or EMBEDDING. {@code status}:
 * SUCCEEDED, ERROR, or CANCELLED.
 */
final class LlmCallEntry {

    /** Key under which a vendor adapter hands over the request bodies it sent; moved into {@code request}. */
    static final String VENDOR_REQUESTS = "vendorRequests";

    final UUID id = UuidV7.generate();
    CallContext context;
    ModelRole role;
    String mode;
    ResolvedModel model;
    PromptDocument prompt;
    final Map<String, Object> parameters = new LinkedHashMap<>();
    Map<String, Object> request = new LinkedHashMap<>();
    Object response;
    Object result;
    String responseText;
    String status = "SUCCEEDED";
    String error;
    TokenUsage usage = TokenUsage.NONE;
    String answeringModel;
    Long latencyMs;
    UUID batchId;
    String batchCustomId;
    Instant startedAt = Instant.now();
    Instant finishedAt;
    /** Set once the row has been handed to the log (written or attempted), so a failure is never logged twice. */
    boolean logged;

    LlmCallEntry(CallContext context, ModelRole role, String mode, ResolvedModel model) {
        this.context = context;
        this.role = role;
        this.mode = mode;
        this.model = model;
    }

    /** Where the call comes from, for a log line: the purpose (stage), the book, the prompt and the model. */
    String where() {
        return "purpose=" + (context == null ? null : context.purpose()) + " book="
                + (context == null ? null : context.bookId()) + " prompt=" + (prompt == null ? null : prompt.id())
                + " model=" + (model == null ? null : model.vendor() + "/" + model.model());
    }

    LlmCallEntry prompt(PromptDocument prompt) {
        this.prompt = prompt;
        return this;
    }

    LlmCallEntry parameter(String name, Object value) {
        parameters.put(name, value);
        return this;
    }

    LlmCallEntry batch(UUID batchId, String customId) {
        this.batchId = batchId;
        this.batchCustomId = customId;
        return this;
    }

    /** Stores the response and moves the vendor request bodies it carries next to the logical request. */
    LlmCallEntry rawResponse(Object response) {
        if (response instanceof Map<?, ?> map && map.containsKey(VENDOR_REQUESTS)) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            Object bodies = copy.remove(VENDOR_REQUESTS);
            if (bodies instanceof java.util.Collection<?> c && !c.isEmpty()) {
                request.put(VENDOR_REQUESTS, bodies);
            }
            this.response = copy;
        } else {
            this.response = response;
        }
        return this;
    }

    LlmCallEntry succeeded(Object response, Object result, String responseText, TokenUsage usage,
            String answeringModel) {
        rawResponse(response);
        this.result = result;
        this.responseText = responseText;
        this.usage = usage == null ? TokenUsage.NONE : usage;
        this.answeringModel = answeringModel;
        return this;
    }

    LlmCallEntry failed(String error) {
        this.status = "ERROR";
        this.error = error;
        return this;
    }

    /** The consumer of a stream stopped listening; whatever arrived until then is kept. */
    LlmCallEntry cancelled(String error) {
        this.status = "CANCELLED";
        this.error = error;
        return this;
    }

    LlmCallEntry timing(Instant started, Instant finished) {
        this.startedAt = started;
        this.finishedAt = finished;
        this.latencyMs = finished.toEpochMilli() - started.toEpochMilli();
        return this;
    }

    /** What is known of a response that did not complete. */
    LlmCallEntry partial(Object response, String responseText, TokenUsage usage, String answeringModel) {
        rawResponse(response);
        this.responseText = responseText;
        this.usage = usage == null ? TokenUsage.NONE : usage;
        this.answeringModel = answeringModel;
        return this;
    }

    static String describe(com.personallibrary.model.ModelException e) {
        return e.code() + ": " + e.getMessage();
    }
}
