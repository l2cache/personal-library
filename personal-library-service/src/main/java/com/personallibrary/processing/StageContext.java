package com.personallibrary.processing;

import java.util.UUID;
import java.util.function.Function;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a stage knows about the execution it runs in, and the only way it may write its output.
 *
 * <p>An execution holds a lease on its job. The lease can be lost (the process stalled past it and another worker took
 * the job over) or the application can be shutting down; either way the stage is told by {@link #checkActive()}, which
 * it MUST call at least once per page, batch or model call, and by the fence in {@link #fenced} and
 * {@link #complete}. Output written through the context is committed only while this execution still owns the job, so
 * a stale execution can never write; output written any other way is not protected.
 */
public interface StageContext {

    BookId bookId();

    IndexingMode mode();

    /** 1 for the first execution, higher after failed attempts (crash takeovers and shutdowns do not count). */
    int attempt();

    /** The trace of this execution; model calls made by the stage are logged under it. */
    UUID traceId();

    /**
     * Cooperative cancellation point.
     *
     * @throws StageCancelledException when the lease was lost or the application is shutting down; the stage lets it
     *                                 propagate
     */
    void checkActive();

    /**
     * Runs {@code work} in one transaction that first verifies that this execution still owns the job and holds a
     * share lock on the job row, so the job cannot be taken over while the transaction is open. Use it for every
     * intermediate write. Keep the transaction short.
     *
     * @throws StageCancelledException when this execution no longer owns the job; nothing is committed
     */
    <T> T fenced(Function<JdbcTemplate, T> work);

    /**
     * Runs {@code work} in one transaction that verifies and exclusively locks the job row, performs the final output
     * writes, and marks the job {@code DONE} or {@code SKIPPED} with the returned outcome, atomically. The stage
     * returns the outcome from {@code runOnline}. Call it at most once, as the last step.
     *
     * @throws StageCancelledException when this execution no longer owns the job; nothing is committed
     */
    StageOutcome complete(Function<JdbcTemplate, StageOutcome> work);
}
