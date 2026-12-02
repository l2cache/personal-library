package com.personallibrary.retrieval.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The candidate pool of a hybrid search ({@code personal-library.retrieval.pool}): the best {@code vectorCandidates}
 * passages of the vector leg and the best {@code textCandidates} of the full-text leg, each passage once
 * ({@link UnionPool}). Together they are the pool a search asks for ({@code RetrievalSettings.candidates}, 60 by
 * default); a search that asks for another size gets the legs in the same proportion (120: 80 and 40).
 *
 * @param vectorCandidates passages of the vector leg that enter the pool
 * @param textCandidates   passages of the full-text leg that enter the pool
 */
@ConfigurationProperties("personal-library.retrieval.pool")
record PoolProperties(@DefaultValue("40") int vectorCandidates, @DefaultValue("20") int textCandidates) {

    PoolProperties {
        if (vectorCandidates < 1) {
            throw new IllegalArgumentException("personal-library.retrieval.pool.vector-candidates must be at least 1");
        }
        if (textCandidates < 1) {
            throw new IllegalArgumentException("personal-library.retrieval.pool.text-candidates must be at least 1");
        }
    }

    static PoolProperties defaults() {
        return new PoolProperties(40, 20);
    }

    /** How many passages of the vector leg a pool of {@code size} takes: the configured share, at least 1, at most {@code size - 1}. */
    int vectorShare(int size) {
        long share = Math.round((double) size * vectorCandidates / (vectorCandidates + textCandidates));
        return (int) Math.max(1, Math.min(Math.max(1, size - 1), share));
    }

    /** How many passages of the full-text leg a pool of {@code size} takes: what the vector leg leaves, at least 1. */
    int textShare(int size) {
        return Math.max(1, size - vectorShare(size));
    }
}
