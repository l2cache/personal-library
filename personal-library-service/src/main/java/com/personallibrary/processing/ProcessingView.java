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
     * {@code degradedReason} ended with a fallback result because a vendor call failed.
     */
    public record StageView(StageKey stage, Set<StageKey> after, String status, int attempts, Instant startedAt,
            Instant finishedAt, String summary, String error, String degradedReason) {
    }
}
