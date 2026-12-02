package com.personallibrary.retrieval.internal;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The passage reranker ({@code personal-library.retrieval.rerank}).
 *
 * @param enabled          null: reranking is on while the reranker's vendor can be called; true: on, and a reranker that
 *                         cannot be called is reported with every search; false: off. A search's own
 *                         {@code RetrievalSettings.rerank} overrides it
 * @param vendor           the reranker's vendor
 * @param model            its model
 * @param candidates       the best passages of the candidate pool that are reranked
 * @param maxDocumentChars a passage is cut to this many characters before it is sent
 * @param timeout          the longest the call may take, retries included
 * @param pause            after a call fails by timeout, server error or I/O failure the reranker is skipped for this long
 *                         (the searches in that time keep the similarity order and say so), so a vendor that is down does not
 *                         cost every search the timeout
 */
@ConfigurationProperties("personal-library.retrieval.rerank")
record RerankProperties(Boolean enabled, @DefaultValue("voyage") String vendor, @DefaultValue("rerank-2.5") String model,
        @DefaultValue("60") int candidates, @DefaultValue("4000") int maxDocumentChars,
        @DefaultValue("4s") Duration timeout, @DefaultValue("30s") Duration pause) {

    RerankProperties {
        if (candidates < 2) {
            throw new IllegalArgumentException("personal-library.retrieval.rerank.candidates must be at least 2");
        }
        if (maxDocumentChars < 200) {
            throw new IllegalArgumentException("personal-library.retrieval.rerank.max-document-chars must be at least 200");
        }
        if (pause.isNegative()) {
            throw new IllegalArgumentException("personal-library.retrieval.rerank.pause must not be negative");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("personal-library.retrieval.rerank.timeout must be positive");
        }
    }
}
