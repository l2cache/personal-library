package com.personallibrary.shared;

import java.util.Map;

import org.springframework.http.HttpStatus;

/**
 * An error that is reported to API clients as {@code application/problem+json} with a machine-readable code and
 * optional extra problem properties (for example the id of the existing book of a duplicate upload).
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> properties;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, Map<String, Object> properties) {
        super(message);
        this.status = status;
        this.code = code;
        this.properties = Map.copyOf(properties);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
