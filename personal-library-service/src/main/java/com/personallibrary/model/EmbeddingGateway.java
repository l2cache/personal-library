package com.personallibrary.model;

import java.util.List;
import java.util.UUID;

public interface EmbeddingGateway {

    enum Purpose { DOCUMENT, QUERY }

    /**
     * Embeds {@code texts}. Vendor and model null select the configured default embedding model.
     *
     * @param references where each text comes from (for example a chunk id), same length as {@code texts} or empty;
     *                   an entry may be null. The call log keeps a text that has a reference only as its length and
     *                   SHA-256 plus the reference, and a text without one verbatim, so the row stays explanatory
     *                   without duplicating the chunk table.
     */
    record Call(String vendor, String model, List<String> texts, Purpose purpose, CallContext context,
            List<String> references) {

        public Call {
            texts = List.copyOf(texts);
            references = references == null ? List.of()
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(references));
            if (!references.isEmpty() && references.size() != texts.size()) {
                throw new IllegalArgumentException("references must be empty or have one entry per text");
            }
        }

        public Call(String vendor, String model, List<String> texts, Purpose purpose, CallContext context) {
            this(vendor, model, texts, purpose, context, List.of());
        }

        public static Call of(List<String> texts, Purpose purpose, CallContext context) {
            return new Call(null, null, texts, purpose, context);
        }

        /** The same call with a reference per text. */
        public Call withReferences(List<String> references) {
            return new Call(vendor, model, texts, purpose, context, references);
        }

        /** The reference of text {@code index}, or null. */
        public String reference(int index) {
            return references.isEmpty() ? null : references.get(index);
        }
    }

    record Result(UUID callId, List<float[]> vectors, int dimensions, TokenUsage usage, ResolvedModel model,
            long latencyMs) {
    }

    /**
     * The embedding model a call without vendor and model uses, after substitution (a vendor without a key is
     * replaced by the configured alternative; the stub profile answers with the stub): the vendor and model that will
     * produce the vectors and their size. Together they identify an embedding space.
     *
     * @param requestedVendor the vendor the configuration names; differs from {@code vendor} when substituted
     */
    record ModelInfo(String vendor, String model, int dimensions, String requestedVendor, String requestedModel) {

        public boolean substituted() {
            return !vendor.equals(requestedVendor) || !model.equals(requestedModel);
        }
    }

    /** What one request to an embedding model may hold: the texts, the tokens in all of them and in one text. */
    record Limits(int maxTexts, int maxRequestTokens, int maxTextTokens) {
    }

    /**
     * @throws ModelException {@code MODEL_NOT_IN_CATALOG} when no embedding model is configured, or the vendor
     *                        errors of the resolver when neither the model nor its substitute can be called
     */
    ModelInfo defaultModel();

    /**
     * What a call for this vendor and model would use after substitution, and its vector size; the requested pair is
     * kept in {@code requestedVendor}/{@code requestedModel}. Unlike {@link #defaultModel()} the pair is the caller's.
     *
     * @throws ModelException the vendor errors of the resolver, {@code MODEL_NOT_IN_CATALOG} without a vector size
     */
    ModelInfo resolve(String vendor, String model);

    /** The request limits of the vendor's embedding model. */
    Limits limits(String vendor, String model);

    /** Embeds all texts in one vendor request and logs it; the vectors are not stored in the call log. */
    Result embed(Call call);
}
