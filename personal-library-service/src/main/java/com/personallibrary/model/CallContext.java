package com.personallibrary.model;

import java.util.UUID;

/** Why a model call is made and what it belongs to; stored with every call-log row. */
public record CallContext(UUID traceId, String purpose, UUID bookId, UUID conversationId, UUID messageId,
        UUID parentCallId) {

    /** A context for {@code purpose} in the running {@link TraceContext}, or in a fresh trace. */
    public static CallContext of(String purpose) {
        UUID trace = TraceContext.current() != null ? TraceContext.current() : TraceContext.newTraceId();
        return new CallContext(trace, purpose, null, null, null, null);
    }

    public CallContext forBook(UUID bookId) {
        return new CallContext(traceId, purpose, bookId, conversationId, messageId, parentCallId);
    }

    public CallContext forMessage(UUID conversationId, UUID messageId) {
        return new CallContext(traceId, purpose, bookId, conversationId, messageId, parentCallId);
    }

    public CallContext withParent(UUID parentCallId) {
        return new CallContext(traceId, purpose, bookId, conversationId, messageId, parentCallId);
    }
}
