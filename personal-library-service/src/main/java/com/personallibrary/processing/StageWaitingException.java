package com.personallibrary.processing;

/**
 * Thrown by a stage that cannot go on because an outside service is down or limiting it (a vendor outage, a rate
 * limit): the job goes back to the queue and runs again after a growing pause, without using up one of its attempts,
 * and its summary says what it waits for. After {@code personal-library.processing.waiting-horizon} of waiting the job
 * fails with this message instead (the retry button then queues it again). Use it only for conditions that pass.
 */
public class StageWaitingException extends RuntimeException {

    public StageWaitingException(String message, Throwable cause) {
        super(message, cause);
    }
}
