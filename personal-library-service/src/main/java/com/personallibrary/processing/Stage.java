package com.personallibrary.processing;

import java.util.List;
import java.util.Set;

import com.personallibrary.model.BatchGateway;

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
     * Whether the stages behind this one are queued again together with it when {@link #outdated} says so. A stage
     * whose outdated state only means that it still has something to add beside its results (embeddings in a space
     * that is being filled) answers false: what the stages behind it read did not change. Default: true.
     */
    default boolean outdatedInvalidatesDependents() {
        return true;
    }

    /**
     * Whether the stage reads the extracted text. For a book whose PDF has no usable text layer the engine marks such
     * a stage {@code SKIPPED} (with the reason) instead of running it; stages that do not read the text (cover, PDF
     * page labels, contents from the outline or the owner) keep running. Default: false.
     */
    default boolean requiresTextLayer() {
        return false;
    }

    /**
     * Whether the stage only enriches the book (tags, categories, summaries): the book is usable without it. An
     * enrichment stage does not take part in the book's indexing status: while it runs, waits for a batch, waits for
     * a vendor or fails, the book is {@code READY} as soon as its other stages are done, and the stage shows its own
     * state in the processing view. Default: false.
     */
    default boolean enrichment() {
        return false;
    }

    /**
     * Whether the stage goes on while another stage of the book waits for the owner's decision on batch indexing
     * ({@code BATCH_INCOMPLETE}): a soft predecessor in that state does not hold it back, because it does not need that
     * stage's result. It still never starts a vendor batch of its own behind the owner's back: when it would, it waits
     * (visibly) for the owner's choice. Default: false.
     */
    default boolean proceedsWhileOwnerDecides() {
        return false;
    }

    /** Called before {@link #runOnline} and {@link #toBatchRequests}; gathers inputs. Default: nothing. */
    default void prepare(StageContext context) throws Exception {
    }

    /** Does the work now, with online calls. A thrown exception fails the attempt (retried with backoff). */
    StageOutcome runOnline(StageContext context) throws Exception;

    /**
     * Whether the stage can send model work to vendor batch APIs when the book is indexed in {@code BATCH} mode. A
     * stage that does not runs online in either mode. The engine then runs the stage in rounds: it applies the results
     * of the batches that ended ({@link #applyBatchResults}), asks what is still missing ({@link #toBatchRequests}) and
     * submits it, and suspends the job ({@code AWAITING_BATCH}, no attempt used) until the batches end. When nothing is
     * missing, or the vendor cannot batch it, or the rounds are used up, {@link #runOnline} finishes the work and
     * completes the stage, so {@code runOnline} MUST do only what is still missing (it already does: a stage reuses
     * its stored answers).
     */
    default boolean supportsBatch() {
        return false;
    }

    /**
     * The requests that are still missing, as work for a vendor batch. Called in {@code BATCH} mode before every
     * submit; it MUST NOT write and MUST be derived from what is stored (so that a run that repeats asks for the
     * same, and nothing that was already answered). An empty list means that nothing needs a batch.
     */
    default List<BatchGateway.Work> toBatchRequests(StageContext context) throws Exception {
        throw new UnsupportedOperationException(key() + " does not support batch mode");
    }

    /**
     * Applies the results of ended batches (answers matched to the work by {@code key}, never by position; failed,
     * expired and cancelled requests have no answer and are asked again). MUST write through the context and MUST be
     * idempotent: the same item applied twice changes nothing.
     */
    default void applyBatchResults(StageContext context, List<BatchGateway.Item> items) throws Exception {
        throw new UnsupportedOperationException(key() + " does not support batch mode");
    }
}
