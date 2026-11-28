package com.personallibrary.model;

import org.springframework.http.HttpStatus;

import com.personallibrary.shared.ApiException;

/** A failure of the model layer, reported to API clients with a machine-readable code. */
public class ModelException extends ApiException {

    public ModelException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static ModelException unavailable(String message) {
        return new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE", message);
    }
}
