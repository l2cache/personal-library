package com.personallibrary.model.internal;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.TokenUsage;

/** Adapter of one vendor for the reranking role. */
public interface RerankVendor {

    /** @param scores one score per document in the order of the request */
    record Response(double[] scores, TokenUsage usage, String answeringModel, Map<String, Object> raw) {
    }

    String key();

    /** @param timeout the longest the call may take with its retries; null: the adapter's own timeout */
    Response rerank(String model, String query, List<String> documents, Duration timeout);
}
