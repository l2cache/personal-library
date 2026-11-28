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

/** One row of the call log under construction. {@code mode}: ONLINE, STREAM, BATCH, DECISION or EMBEDDING. */
public final class LlmCallEntry {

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

    public LlmCallEntry(CallContext context, ModelRole role, String mode, ResolvedModel model) {
        this.context = context;
        this.role = role;
        this.mode = mode;
        this.model = model;
    }

    public UUID id() {
        return id;
    }

    public LlmCallEntry prompt(PromptDocument prompt) {
        this.prompt = prompt;
        return this;
    }

    public LlmCallEntry parameter(String name, Object value) {
        parameters.put(name, value);
        return this;
    }

    public LlmCallEntry parameters(Map<String, Object> values) {
        parameters.putAll(values);
        return this;
    }

    public LlmCallEntry request(Map<String, Object> request) {
        this.request = request;
        return this;
    }

    public LlmCallEntry batch(UUID batchId, String customId) {
        this.batchId = batchId;
        this.batchCustomId = customId;
        return this;
    }

    public LlmCallEntry succeeded(Object response, Object result, String responseText, TokenUsage usage,
            String answeringModel) {
        this.response = response;
        this.result = result;
        this.responseText = responseText;
        this.usage = usage == null ? TokenUsage.NONE : usage;
        this.answeringModel = answeringModel;
        return this;
    }

    public LlmCallEntry failed(String error) {
        this.status = "ERROR";
        this.error = error;
        return this;
    }

    public LlmCallEntry timing(Instant started, Instant finished) {
        this.startedAt = started;
        this.finishedAt = finished;
        this.latencyMs = finished.toEpochMilli() - started.toEpochMilli();
        return this;
    }
}
