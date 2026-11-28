package com.personallibrary.processing;

/**
 * Thrown inside a stage when its execution must stop: the lease was lost to another worker, or the application is
 * shutting down. It is not a failure of the stage and does not count as an attempt.
 */
public class StageCancelledException extends RuntimeException {

    /** Why the execution stopped. */
    public enum Reason {
        /** Another worker owns the job now; whatever this execution produced is discarded. */
        LEASE_LOST,
        /** The application is stopping; the job goes back to the queue at once. */
        SHUTDOWN
    }

    private final Reason reason;

    public StageCancelledException(Reason reason) {
        super("Stage execution cancelled: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
