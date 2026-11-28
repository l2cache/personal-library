package com.personallibrary.processing;

/**
 * Thrown by a stage whose failure no retry can cure (a rejected API key, a model that does not exist): the job is
 * {@code FAILED} at once with this message, which the owner reads, and the retry button queues it again after the cause
 * is fixed.
 */
public class StageFatalException extends RuntimeException {

    public StageFatalException(String message, Throwable cause) {
        super(message, cause);
    }
}
