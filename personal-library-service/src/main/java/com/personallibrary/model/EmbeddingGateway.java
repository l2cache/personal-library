package com.personallibrary.model;

import java.util.List;
import java.util.UUID;

public interface EmbeddingGateway {

    enum Purpose { DOCUMENT, QUERY }

    /**
     * Embeds {@code texts}. Vendor and model null select the configured default embedding model.
     */
    record Call(String vendor, String model, List<String> texts, Purpose purpose, CallContext context) {

        public Call {
            texts = List.copyOf(texts);
        }

        public static Call of(List<String> texts, Purpose purpose, CallContext context) {
            return new Call(null, null, texts, purpose, context);
        }
    }

    record Result(UUID callId, List<float[]> vectors, int dimensions, TokenUsage usage, ResolvedModel model,
            long latencyMs) {
    }

    /** Embeds all texts in one vendor request and logs it; the vectors are not stored in the call log. */
    Result embed(Call call);
}
