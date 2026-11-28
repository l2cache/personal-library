package com.personallibrary.model;

import org.springframework.http.HttpStatus;

import com.personallibrary.shared.ApiException;

/** A failure of the model layer, reported to API clients with a machine-readable code. */
public class ModelException extends ApiException {

    private final String finishReason;

    public ModelException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    /** @param finishReason why the vendor stopped when it did answer (see {@link GenerationResult}), else null */
    public ModelException(HttpStatus status, String code, String message, String finishReason) {
        super(status, code, message);
        this.finishReason = finishReason;
    }

    /** Why the vendor stopped when the failure is about an answer it gave; null otherwise. */
    public String finishReason() {
        return finishReason;
    }

    /** True when the answer was cut off at the output limit. */
    public boolean truncated() {
        return GenerationResult.isLengthStop(finishReason);
    }

    public static ModelException unavailable(String message) {
        return new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE", message);
    }
}
