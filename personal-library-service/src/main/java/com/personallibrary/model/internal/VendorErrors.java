package com.personallibrary.model.internal;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

/** Maps the failures of vendor clients to the model layer's error codes. */
final class VendorErrors {

    private VendorErrors() {
    }

    static ModelException translate(RuntimeException e) {
        if (e instanceof ModelException me) {
            return me;
        }
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            for (Throwable s : t.getSuppressed()) { // OkHttp wraps a failure of an async call as "canceled due to"
                if (s instanceof ModelException refused && "VENDOR_REDIRECT_REFUSED".equals(refused.code())) {
                    return refused;
                }
            }
            Integer status = null;
            if (t instanceof com.anthropic.errors.AnthropicServiceException a) {
                status = a.statusCode();
            } else if (t instanceof com.openai.errors.OpenAIServiceException o) {
                status = o.statusCode();
            } else if (t instanceof org.springframework.ai.systemone.api.exception.SystemOneApiException s) {
                status = s.status();
            }
            if (status != null) {
                return fromStatus(status, t.getMessage());
            }
        }
        ModelException failure = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                "The model call failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        failure.initCause(e);
        return failure;
    }

    private static ModelException fromStatus(int status, String message) {
        if (status == 401 || status == 403) {
            return new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_AUTH_FAILED",
                    "The vendor rejected the API key (HTTP " + status + ")");
        }
        if (status == 429) {
            return new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "VENDOR_RATE_LIMITED",
                    "The vendor rate limit was hit (HTTP 429)");
        }
        return new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                "The vendor answered HTTP " + status + ": " + message);
    }
}
