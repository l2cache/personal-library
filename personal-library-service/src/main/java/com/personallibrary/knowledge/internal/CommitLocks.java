package com.personallibrary.knowledge.internal;

import java.util.concurrent.ThreadLocalRandom;

import com.personallibrary.processing.StageContext;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The advisory locks the commits of the knowledge stages take (one key per stage, see {@code ConceptLinker.COMMIT_LOCK} and
 * {@code OverlapStage.COMMIT_LOCK}). A commit that waits for such a lock inside its transaction holds a pooled connection
 * while it waits, and the pool is small next to the workers (heartbeats, requests). So a commit only tries the lock
 * ({@code pg_try_advisory_xact_lock}); when another commit holds it, the transaction is given up at once and the stage
 * pauses without a connection ({@link #pause}) before it tries again in a new transaction.
 */
final class CommitLocks {

    private static final long FIRST_PAUSE_MILLIS = 20;
    private static final long LONGEST_PAUSE_MILLIS = 400;

    private CommitLocks() {
    }

    /** The lock is held by another commit: the transaction is given up and tried again. */
    static final class Busy extends RuntimeException {
        Busy() {
            super(null, null, false, false);
        }
    }

    /** Takes the transaction lock of the key when it is free; false when another transaction holds it. */
    static boolean tryLock(JdbcTemplate t, int key) {
        return Boolean.TRUE.equals(t.queryForObject("SELECT pg_try_advisory_xact_lock(?, 0)", Boolean.class, key));
    }

    /** Waits (no connection held) before the {@code attempt}-th new try: 20 ms, doubling up to 400 ms, with some jitter. */
    static void pause(StageContext context, int attempt) {
        context.checkActive();
        long millis = Math.min(LONGEST_PAUSE_MILLIS, FIRST_PAUSE_MILLIS << Math.min(attempt, 5))
                + ThreadLocalRandom.current().nextLong(FIRST_PAUSE_MILLIS);
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        context.checkActive();
    }
}
