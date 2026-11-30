package com.personallibrary.knowledge.internal;

import java.util.function.Supplier;

import com.personallibrary.model.ModelException;
import com.personallibrary.processing.StageFatalException;
import com.personallibrary.processing.StageWaitingException;

/** How a stage treats a failed model call: a rejected key fails it, a service that is down makes it wait. */
final class StageVendor {

    private StageVendor() {
    }

    /**
     * Runs the call. A rejected key fails the stage at once ({@code doing} completes "while ..."), a service that is
     * rate limited or down makes it wait, any other model error is thrown as it is.
     */
    static <T> T call(String doing, Supplier<T> call) {
        try {
            return call.get();
        } catch (ModelException e) {
            switch (e.code()) {
                case "VENDOR_AUTH_FAILED" -> throw new StageFatalException("A model vendor rejected the API key while "
                        + doing + ". Fix the key and press Retry.", e);
                case "VENDOR_RATE_LIMITED", "MODEL_VENDOR_UNAVAILABLE", "MODEL_CALL_FAILED", "MODEL_CALL_TIMEOUT" ->
                        throw new StageWaitingException("the model service is not answering (" + e.getMessage() + ")",
                                e);
                default -> throw e;
            }
        }
    }
}
