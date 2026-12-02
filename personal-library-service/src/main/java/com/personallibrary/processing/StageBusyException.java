package com.personallibrary.processing;

import java.time.Duration;

/**
 * Thrown by a stage that must run alone (a library-wide stage that compares a book with all the others) when another
 * book's execution holds that turn: the job goes back to the queue, due after {@link #retryAfter()}, and its worker is
 * free for other stages. Unlike {@link StageWaitingException} it is not about an outside service: no attempt is used,
 * there is no horizon after which the job fails, and the pause does not grow. The message is the job's summary while it
 * waits.
 */
public class StageBusyException extends RuntimeException {

    private final Duration retryAfter;

    public StageBusyException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    /** How long the job stays in the queue before a worker may take it again (it may be woken earlier). */
    public Duration retryAfter() {
        return retryAfter;
    }
}
