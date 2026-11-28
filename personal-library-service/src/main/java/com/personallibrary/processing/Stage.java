package com.personallibrary.processing;

import java.util.List;
import java.util.Set;

import com.personallibrary.model.BatchGateway.BatchItem;
import com.personallibrary.model.BatchGateway.BatchItemResult;

/**
 * One step of the per-book pipeline. A stage is a Spring bean that declares its own predecessors; the engine collects
 * all beans, validates that the graph has no unknown predecessor and no cycle, and runs a stage for a book once every
 * predecessor is {@code DONE} or {@code SKIPPED}. A stage MUST be idempotent: the engine may run it again after a
 * crash or a retry, so its output is replaced (delete and rewrite in one transaction), never appended. A stage writes
 * only through the {@link StageContext} it is given, which verifies that its execution still owns the job.
 */
public interface Stage {

    StageKey key();

    /** The stages that must have finished before this one starts. */
    default Set<StageKey> after() {
        return Set.of();
    }

    /**
     * Stages that must have finished, {@code FAILED} included, before this one starts, but whose failure does not
     * block it: this stage works without their result (or with a fallback) and reads what they stored, if anything.
     * When such a predecessor is retried after a failure, this stage runs again. Default: none.
     */
    default Set<StageKey> softAfter() {
        return Set.of();
    }

    /**
     * The version of the stage's output. A book whose job for this stage finished with a lower version runs the stage
     * and everything behind it again the next time its jobs are queued (at startup and after an upload), so a change
     * of what a stage produces reaches the books processed earlier. Raise it when the output changes. Default: 1.
     */
    default int version() {
        return 1;
    }

    /**
     * Whether the output of a finished job is no longer what the book needs although the code did not change (for
     * example the embeddings are missing in a space that became active since). The next time the book's jobs are
     * queued (startup, upload) such a stage runs again with the stages behind it. Only {@code DONE} and
     * {@code SKIPPED} jobs are asked: a failed one waits for the retry. Must be cheap and must not write. Default:
     * false.
     */
    default boolean outdated(com.personallibrary.shared.BookId bookId) {
        return false;
    }

    /**
     * Whether the stage reads the extracted text. For a book whose PDF has no usable text layer the engine marks such
     * a stage {@code SKIPPED} (with the reason) instead of running it; stages that do not read the text (cover, PDF
     * page labels, contents from the outline or the owner) keep running. Default: false.
     */
    default boolean requiresTextLayer() {
        return false;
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
