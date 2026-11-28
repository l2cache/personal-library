package com.personallibrary.shared;

import org.springframework.http.HttpStatus;

/**
 * An error that is reported to API clients as {@code application/problem+json} with a machine-readable code.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}