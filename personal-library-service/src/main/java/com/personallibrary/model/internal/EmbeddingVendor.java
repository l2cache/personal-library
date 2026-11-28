package com.personallibrary.model.internal;

import java.util.List;
import java.util.Map;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.TokenUsage;

/** Adapter of one vendor for the embeddings role. */
public interface EmbeddingVendor {

    record Response(List<float[]> vectors, int dimensions, TokenUsage usage, String answeringModel,
            Map<String, Object> raw) {
    }

    String key();

    /** @param dimensions requested vector size from the catalog, null for the model's own */
    Response embed(String model, Integer dimensions, List<String> texts, EmbeddingGateway.Purpose purpose);
}
