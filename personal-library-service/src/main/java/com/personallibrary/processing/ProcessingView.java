package com.personallibrary.processing;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.IndexingStatus;

/** The processing state of one book: the aggregated status and every stage job in pipeline order. */
public record ProcessingView(IndexingStatus indexingStatus, IndexingMode mode, List<StageView> stages) {

    /**
     * One stage job; {@code status} is PENDING, RUNNING, AWAITING_BATCH, DONE, FAILED or SKIPPED. A DONE job with a
     * {@code degradedReason} ended with a fallback result because a vendor call failed. {@code waitingForOwner}: the
     * stage is queued but cannot go on until the owner decides about the batch indexing of another stage of the book
     * (a client need not poll for it).
     */
    public record StageView(StageKey stage, Set<StageKey> after, String status, int attempts, Instant startedAt,
            Instant finishedAt, String summary, String error, String degradedReason, BatchView batch, boolean enrichment,
            boolean waitingForOwner) {
    }

    /**
     * The vendor batches a stage waits for: how many requests there are and how many the vendor has finished; null
     * for a stage that has no batch pending. {@code detail} says what is wrong, if anything (a status check failed,
     * the submit is not yet confirmed).
     */
    public record BatchView(String vendor, Instant submittedAt, Instant expiresAt, int batches, int requests,
            int done, int failed, String detail) {
    }
}
