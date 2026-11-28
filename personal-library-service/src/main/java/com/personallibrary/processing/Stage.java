package com.personallibrary.processing;

import java.util.List;
import java.util.Set;

import com.personallibrary.model.BatchGateway.BatchItem;
import com.personallibrary.model.BatchGateway.BatchItemResult;

/**
 * One step of the per-book pipeline. A stage is a Spring bean that declares its own predecessors; the engine collects
 * all beans, validates that the graph has no unknown predecessor and no cycle, and runs a stage for a book once every
 * predecessor is {@code DONE} or {@code SKIPPED}. A stage MUST be idempotent: the engine may run it again after a
 * crash or a retry, so its output is replaced (delete and rewrite in one transaction), never appended.
 */
public interface Stage {

    StageKey key();

    /** The stages that must have finished before this one starts. */
    default Set<StageKey> after() {
        return Set.of();
    }

    /** Called before {@link #runOnline} and {@link #toBatchRequests}; gathers inputs. Default: nothing. */
    default void prepare(StageContext context) throws Exception {
    }

    /** Does the work now, with online calls. A thrown exception fails the attempt (retried with backoff). */
    StageOutcome runOnline(StageContext context) throws Exception;

    /** Whether the stage can run in batch mode through {@link #toBatchRequests} / {@link #applyBatchResults}. */
    default boolean supportsBatch() {
        return false;
    }

    /** The requests to submit as a vendor batch. Only called when {@link #supportsBatch()}. */
    default List<BatchItem> toBatchRequests(StageContext context) throws Exception {
        throw new UnsupportedOperationException(key() + " does not support batch mode");
    }

    /** Applies the results of the submitted batch. Only called when {@link #supportsBatch()}. */
    default StageOutcome applyBatchResults(StageContext context, List<BatchItemResult> results) throws Exception {
        throw new UnsupportedOperationException(key() + " does not support batch mode");
    }
}
