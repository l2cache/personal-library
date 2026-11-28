package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;

/**
 * Decides which chunks go into which embedding request: first step of embedding, before any vector is obtained or
 * stored. A request holds at most as many texts and tokens as the smaller of the configured batch size and the
 * vendor's limit; the order of the chunks is kept.
 */
final class EmbeddingPlanner {

    /** A chunk to embed: its id and the estimated tokens of its text. */
    record ChunkRef(UUID id, int tokens) {
    }

    private EmbeddingPlanner() {
    }

    static List<List<ChunkRef>> plan(List<ChunkRef> chunks, EmbeddingGateway.Limits vendor,
            IndexingProperties properties) {
        int maxTexts = Math.min(properties.embedBatchTexts(), vendor.maxTexts());
        int maxTokens = Math.min(properties.embedBatchTokens(), vendor.maxRequestTokens());
        List<List<ChunkRef>> batches = new ArrayList<>();
        List<ChunkRef> current = new ArrayList<>();
        int tokens = 0;
        for (ChunkRef chunk : chunks) {
            if (!current.isEmpty() && (current.size() >= maxTexts || tokens + chunk.tokens() > maxTokens)) {
                batches.add(current);
                current = new ArrayList<>();
                tokens = 0;
            }
            current.add(chunk);
            tokens += chunk.tokens();
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }
}
