package com.personallibrary.model;

import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.shared.UuidV7;

/**
 * The trace id ties together all model calls of one upload, indexing run or question. Callers that make several
 * calls open a trace with {@link #run}; calls made outside a trace get a fresh one.
 */
public final class TraceContext {

    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    /** The trace id of the running scope, or null outside {@link #run}. */
    public static UUID current() {
        return CURRENT.get();
    }

    public static UUID newTraceId() {
        return UuidV7.generate();
    }

    public static <T> T run(UUID traceId, Supplier<T> action) {
        UUID previous = CURRENT.get();
        CURRENT.set(traceId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    public static void run(UUID traceId, Runnable action) {
        run(traceId, () -> {
            action.run();
            return null;
        });
    }
}
