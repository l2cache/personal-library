package com.personallibrary.model.internal;

import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.systemone.api.exception.SystemOneApiException;
import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

/**
 * Maps failures of the decision vendors to error codes: a request that is too large (the splitter reacts to it), a
 * request the vendor considers invalid (a mapping bug), and everything else as {@link VendorErrors} does.
 */
final class DecisionErrors {

    /** TypeSafe answers HTTP 400 {@code max_tokens_exceeded}; other vendors phrase the same condition freely. */
    private static final Pattern TOO_LARGE = Pattern.compile(
            "max_tokens_exceeded|context[_ ]length|too (long|large)|exceeds? the (maximum|limit)",
            Pattern.CASE_INSENSITIVE);

    private DecisionErrors() {
    }

    static ModelException translate(RuntimeException e) {
        if (e instanceof DecisionVendorFailure f) {
            return translate(f.original());
        }
        if (e instanceof ModelException me) {
            return me;
        }
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            Integer status = null;
            String detail = null;
            if (t instanceof SystemOneApiException s) {
                status = s.status();
                detail = s.validationErrors() == null || s.validationErrors().isEmpty()
                        ? String.valueOf(s.errorMessage() != null ? s.errorMessage() : s.body())
                        : s.validationErrors().stream()
                                .map(v -> String.join(".", v.loc()) + ": " + v.msg())
                                .collect(Collectors.joining("; "));
                if (s.body() != null && TOO_LARGE.matcher(s.body()).find()) {
                    detail = "max_tokens_exceeded " + detail;
                }
            } else if (t instanceof com.openai.errors.OpenAIServiceException o) {
                status = o.statusCode();
                detail = String.valueOf(o.getMessage());
            }
            if (status != null && (status == 400 || status == 422)) {
                if (status == 400 && TOO_LARGE.matcher(detail).find()) {
                    return DecisionSplitter.tooLarge("The vendor rejected the request as too large: " + detail);
                }
                return new ModelException(HttpStatus.BAD_GATEWAY, "DECISION_REQUEST_INVALID",
                        "The vendor rejected the request (HTTP " + status + "): " + detail);
            }
        }
        return VendorErrors.translate(e);
    }
}
