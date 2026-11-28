package com.personallibrary.model.internal;

import java.util.Map;

/**
 * A vendor request that failed, together with what the vendor answered before it did (status and body of every
 * attempt), so the call log row of the failure holds the vendor's own response.
 */
final class DecisionVendorFailure extends RuntimeException {

    private final transient Map<String, Object> raw;

    DecisionVendorFailure(RuntimeException cause, Map<String, Object> raw) {
        super(cause.getMessage(), cause);
        this.raw = raw;
    }

    /** The exchange as {@link RawExchange#asResponse()}; empty when no attempt reached the vendor. */
    Map<String, Object> raw() {
        return raw;
    }

    RuntimeException original() {
        return (RuntimeException) getCause();
    }
}
