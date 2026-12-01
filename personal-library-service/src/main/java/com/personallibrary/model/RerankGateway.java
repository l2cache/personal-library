package com.personallibrary.model;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Scores documents against a query with a reranking model (role {@link ModelRole#RERANKING}). Every call is logged in
 * {@code llm_call} with the purpose of its {@link CallContext}, including a call that fails before the vendor is reached.
 */
public interface RerankGateway {

    /**
     * @param vendor    the vendor to ask; there is no substitute, a vendor without a key is
     *                  {@code MODEL_VENDOR_UNAVAILABLE}
     * @param documents the texts to score, at most {@link Limits#maxDocuments()}; the caller cuts them to length
     * @param timeout   the longest the whole call may take, retries included; null: the vendor's own timeout
     * @param references where each document comes from (for example a chunk id), same length as {@code documents} or
     *                   empty; the call log keeps a document that has a reference only as its length and SHA-256 plus the
     *                   reference, so a search does not copy its passages into the log
     */
    record Call(String vendor, String model, String query, List<String> documents, CallContext context,
            Duration timeout, List<String> references) {

        public Call {
            documents = List.copyOf(documents);
            references = references == null ? List.of()
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(references));
            if (!references.isEmpty() && references.size() != documents.size()) {
                throw new IllegalArgumentException("references must be empty or have one entry per document");
            }
        }

        public Call(String vendor, String model, String query, List<String> documents, CallContext context,
                Duration timeout) {
            this(vendor, model, query, documents, context, timeout, List.of());
        }

        /** The reference of document {@code index}, or null. */
        public String reference(int index) {
            return references.isEmpty() ? null : references.get(index);
        }
    }

    /** @param scores one relevance score per document of the call, in the order given (higher is more relevant) */
    record Result(UUID callId, double[] scores, TokenUsage usage, ResolvedModel model, long latencyMs) {
    }

    /**
     * What one request to a reranking model may hold.
     *
     * @param maxDocuments     documents in one request
     * @param maxRequestTokens tokens in one request, counted as the vendor counts them: every document plus the query once
     *                         per document
     */
    record Limits(int maxDocuments, int maxRequestTokens) {
    }

    /**
     * What a call for this vendor and model would use, or why it cannot be made now.
     *
     * @throws ModelException {@code MODEL_VENDOR_UNKNOWN}, {@code MODEL_ROLE_UNSUPPORTED} or
     *                        {@code MODEL_VENDOR_UNAVAILABLE} (no key)
     */
    ResolvedModel resolve(String vendor, String model);

    Limits limits(String vendor, String model);

    /** Scores the documents in one vendor request and logs it. @throws ModelException when the call fails */
    Result rerank(Call call);
}
