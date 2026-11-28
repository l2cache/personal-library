package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.TokenUsage;

/**
 * Adapter of one vendor's batch API. It knows the wire formats only; durable state, splitting, polling and the call
 * log are the gateway's business. A vendor serves generation, embeddings or both.
 */
interface BatchVendor {

    /** What one batch may hold; the gateway splits a larger set into several batches. */
    record Limits(int maxRequests, long maxBytes, int maxInputs) {
    }

    /** One request: a generation request or the texts of an embeddings request. */
    record Spec(String customId, GenerationVendor.Request generation, Embedding embedding) {
        static Spec of(String customId, GenerationVendor.Request request) {
            return new Spec(customId, request, null);
        }

        static Spec of(String customId, Embedding embedding) {
            return new Spec(customId, null, embedding);
        }
    }

    record Embedding(String model, Integer dimensions, List<String> texts, EmbeddingGateway.Purpose purpose) {
    }

    /** A batch as the vendor reports it right after the submit and in listings. */
    record Created(String vendorBatchId, Instant createdAt, Instant expiresAt) {
    }

    enum State { IN_PROGRESS, ENDED, FAILED }

    /** @param detail what the vendor says about its state (for example {@code expired}); may be null */
    record Status(State state, int done, int failed, int total, Instant expiresAt, String detail) {
    }

    enum Outcome { SUCCEEDED, ERRORED, EXPIRED, CANCELED }

    /** One result line; the gateway matches it to its request by {@code customId}. */
    record Result(String customId, Outcome outcome, String text, String finishReason, TokenUsage usage,
            String answeringModel, List<float[]> vectors, String errorCode, String error, Object raw) {

        /** A result without the vendor's own JSON (the stub). */
        Result(String customId, Outcome outcome, String text, String finishReason, TokenUsage usage,
                String answeringModel, List<float[]> vectors, String errorCode, String error) {
            this(customId, outcome, text, finishReason, usage, answeringModel, vectors, errorCode, error, null);
        }
    }

    /** A vendor batch found while looking for the one whose submit was not confirmed. */
    record Candidate(String vendorBatchId, Instant createdAt, Instant expiresAt, boolean attributed,
            Integer requests) {

        Candidate(String vendorBatchId, Instant createdAt, Instant expiresAt, boolean attributed) {
            this(vendorBatchId, createdAt, expiresAt, attributed, null);
        }
    }

    String key();

    /**
     * The request of one batch entry as the vendor receives it (Anthropic: custom id and {@code params}; OpenAI and
     * Voyage: the line of the input file), for the call log. The default is the logical request.
     */
    default Object payload(Spec spec) {
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("custom_id", spec.customId());
        if (spec.generation() != null) {
            payload.put("model", spec.generation().model());
            payload.put("system", spec.generation().system());
            payload.put("user", spec.generation().user());
        } else {
            payload.put("model", spec.embedding().model());
            payload.put("input", spec.embedding().texts());
        }
        return payload;
    }

    boolean supportsGeneration();

    boolean supportsEmbeddings();

    Limits limits();

    /** Size of the request as the vendor will receive it, for the byte limit. */
    long estimateBytes(Spec spec);

    /**
     * Submits the requests as one batch. {@code marker} (our batch id) is written into the custom ids and, where the
     * vendor supports it, into the batch metadata.
     *
     * @param model the model of every request (embedding batches carry it once)
     * @throws com.personallibrary.model.ModelException
     */
    Created submit(UUID marker, boolean embeddings, String model, List<Spec> specs);

    Status status(String vendorBatchId);

    /** The results of an ended batch (also a cancelled or expired one: what was done). */
    List<Result> results(String vendorBatchId, boolean embeddings);

    void cancel(String vendorBatchId);

    /**
     * Batches of the vendor created since {@code since}: used to find a batch whose submit was not confirmed. A vendor
     * that can tell which of them carries {@code marker} (batch metadata) returns only those.
     */
    List<Candidate> find(UUID marker, Instant since);

    /** For a candidate that {@link #find} could not attribute: whether its requests carry {@code marker}. */
    default Optional<Boolean> carries(String vendorBatchId, UUID marker) {
        return Optional.empty();
    }
}
