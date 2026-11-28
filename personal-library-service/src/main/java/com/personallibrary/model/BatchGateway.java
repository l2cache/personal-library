package com.personallibrary.model;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Deferred model work through the vendors' batch APIs, kept as durable state (tables {@code model_batch} and
 * {@code model_batch_item}). A stage submits a set of {@link Work} items for its book, suspends, and later reads the
 * {@link #settled settled} results; failed requests are simply missing from them and the stage asks for them again.
 *
 * <p>Everything here survives a restart: a poller (see {@code BatchPoller}) follows every submitted batch until the
 * vendor ends it, and a submit whose answer was lost is found again at the vendor by its marker. Every request and
 * its result is a row of the call log (mode {@code BATCH}, the batch id and the custom id as trace information).
 * Only generation prompts and embeddings can be batched; classification decisions are never accepted here.
 */
public interface BatchGateway {

    /** Whose work a batch is: a stage of a book, and the trace its calls are logged under. */
    record Owner(UUID bookId, String stage, UUID traceId) {
    }

    /** One request. {@code key} is the stage's own correlation id, returned unchanged with the result. */
    sealed interface Work permits GenerationWork, EmbeddingWork {
        String key();
    }

    record GenerationWork(String key, PromptCall call) implements Work {
    }

    /**
     * Texts to embed in one request of the vendor's embeddings endpoint; {@code references} (one per text, for
     * example {@code chunk:<id>}) come back with the result so that the stage can store each vector.
     */
    record EmbeddingWork(String key, String vendor, String model, List<String> texts, List<String> references,
            CallContext context) implements Work {

        public EmbeddingWork {
            texts = List.copyOf(texts);
            references = List.copyOf(references);
            if (references.size() != texts.size()) {
                throw new IllegalArgumentException("references must have one entry per text");
            }
        }
    }

    /** How a request ended. {@code INVALID}: the model answered, but not in the shape the prompt demands. */
    enum ItemStatus { SUCCEEDED, INVALID, ERRORED, EXPIRED, CANCELED }

    record GenerationAnswer(String text, String structuredJson, TokenUsage usage, String answeringModel,
            String finishReason, UUID callId) {

        public boolean truncated() {
            return GenerationResult.isLengthStop(finishReason);
        }
    }

    record EmbeddingAnswer(List<float[]> vectors, int dimensions, TokenUsage usage, UUID callId) {
    }

    /** The result of one request, found by {@code key} (never by position). */
    record Item(UUID batchId, String customId, String key, ItemStatus status, String vendor, String model,
            List<String> references, String errorCode, String error, GenerationAnswer generation,
            EmbeddingAnswer embedding) {

        /** True for the requests a stage can use: an answer exists (valid or not). */
        public boolean answered() {
            return status == ItemStatus.SUCCEEDED || status == ItemStatus.INVALID;
        }
    }

    /** A batch the vendor ended (or that we gave up) and that its stage has not consumed yet. */
    record Settled(UUID batchId, String vendor, String status, List<Item> items) {
    }

    /** What the owner sees of the batches of one stage. */
    record Progress(String vendor, String status, Instant submittedAt, Instant expiresAt, int batches, int requests,
            int done, int failed, String detail) {
    }

    /** Whether {@code work} can go to a vendor batch API now (the vendor has one and a key; the stub always). */
    boolean supports(Work work);

    /**
     * Stores the intent, splits the work into batches within the vendor's limits (requests, bytes, inputs), submits
     * them and logs one call row per request. Returns the ids of the batches that were created.
     *
     * @throws ModelException a vendor refusal ({@code VENDOR_AUTH_FAILED}, {@code MODEL_REQUEST_REJECTED},
     *                        {@code BATCH_NOT_AVAILABLE} (the vendor does not take batch requests from this account),
     *                        {@code VENDOR_RATE_LIMITED}) or an unreachable vendor; batches that may have reached the
     *                        vendor stay {@code PREPARED} and are reconciled by the poller, never submitted twice
     */
    List<UUID> submit(Owner owner, List<? extends Work> work);

    /**
     * How many distinct requests of the stage were asked in batches and how many have an answer, over every round and
     * vendor batch of the book; empty when the stage never used a batch.
     */
    Optional<Tally> tally(UUID bookId, String stage);

    /** @param requests distinct requests asked; @param answered those with an answer; @param vendor the last vendor */
    record Tally(String vendor, int requests, int answered) {
    }

    /** True while a batch of this stage of this book is prepared or submitted and not yet ended. */
    boolean hasUnsettled(UUID bookId, String stage);

    /** The ended batches of the stage that were not consumed yet, with their items. */
    List<Settled> settled(UUID bookId, String stage);

    /** Marks batches as consumed (their stage applied the results) and drops the stored payloads. Idempotent. */
    void consume(Collection<UUID> batchIds);

    /**
     * Of these stages (book id, stage) the ones that have no unsettled batch: whatever they waited for has ended
     * (or never existed), so they can run again.
     */
    List<StageRef> withoutUnsettled(Collection<StageRef> stages);

    record StageRef(UUID bookId, String stage) {
    }

    /** The batches of a stage that are not consumed, summarised; empty when there are none. */
    Optional<Progress> progress(UUID bookId, String stage);

    /**
     * Gives up the outstanding batches of the stage (the book switched to synchronous indexing): results that have
     * ended meanwhile stay for the stage to consume; the rest is cancelled at the vendor and its rows are closed.
     * Returns how many batches were cancelled.
     */
    int abandon(UUID bookId, String stage);

    /** {@link #abandon} for every stage of the book that has an outstanding batch (the owner chose SYNC). */
    int abandonBook(UUID bookId);

    /**
     * One pass of the poller: asks the vendors about every batch that is due, stores the results of the ones that
     * ended and reconciles submits that were not confirmed. The poller thread calls it every
     * {@code personal-library.models.batch.poll-interval}; tests call it themselves. Returns how many batches were
     * looked at.
     */
    int pollDue();
}
