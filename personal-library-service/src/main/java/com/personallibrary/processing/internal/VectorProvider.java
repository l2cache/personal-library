package com.personallibrary.processing.internal;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.StageContext;

/**
 * Second step of embedding: obtains the vectors of a batch of chunk texts in a space. The synchronous implementation
 * asks the embedding gateway now; the batch path can obtain the same vectors from a vendor batch and hand them to the
 * same store.
 */
interface VectorProvider {

    /** A chunk text to embed; {@code chunkId} is the reference the call log keeps for it. */
    record Item(UUID chunkId, String text) {
    }

    /** One vector per item in the order of the items, the tokens the vendor counted and the call that made them. */
    record Vectors(List<float[]> vectors, int tokens, UUID callId) {
    }

    /** @throws RuntimeException when the vendor fails or answers vectors that do not fit the space */
    Vectors obtain(StageContext context, EmbeddingSpace space, List<Item> items);
}
