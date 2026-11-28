package com.personallibrary.catalog;

import java.util.Map;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;

/** An upload that is not eligible; the {@link Reason} gives the HTTP status and the problem code. */
public class UploadRejectedException extends ApiException {

    public enum Reason {
        MISSING_FILE(HttpStatus.BAD_REQUEST),
        NOT_PDF(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
        TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE),
        TOO_MANY_PAGES(HttpStatus.UNPROCESSABLE_CONTENT),
        ENCRYPTED(HttpStatus.UNPROCESSABLE_CONTENT),
        DUPLICATE(HttpStatus.CONFLICT),
        INVALID_METADATA(HttpStatus.BAD_REQUEST);

        private final HttpStatus status;

        Reason(HttpStatus status) {
            this.status = status;
        }

        public String code() {
            return "UPLOAD_" + name();
        }
    }

    private final Reason reason;

    public UploadRejectedException(Reason reason, String message) {
        this(reason, message, Map.of());
    }

    public UploadRejectedException(Reason reason, String message, Map<String, Object> properties) {
        super(reason.status, reason.code(), message, properties);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
