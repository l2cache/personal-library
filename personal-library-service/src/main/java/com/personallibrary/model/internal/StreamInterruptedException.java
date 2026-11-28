package com.personallibrary.model.internal;

import java.util.Map;

import com.personallibrary.model.TokenUsage;

/**
 * A stream ended before its natural end, by a vendor error or because the consumer's sink threw. Carries what is known
 * so far so that the call log can keep the partial answer and the tokens already used.
 */
final class StreamInterruptedException extends RuntimeException {

    private final transient TokenUsage usage;
    private final transient String answeringModel;
    private final transient Map<String, Object> raw;

    StreamInterruptedException(Throwable cause, TokenUsage usage, String answeringModel, Map<String, Object> raw) {
        super(cause.getMessage(), cause);
        this.usage = usage == null ? TokenUsage.NONE : usage;
        this.answeringModel = answeringModel;
        this.raw = raw;
    }

    TokenUsage usage() {
        return usage;
    }

    String answeringModel() {
        return answeringModel;
    }

    Map<String, Object> raw() {
        return raw;
    }
}
