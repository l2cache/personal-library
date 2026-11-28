package com.personallibrary.retrieval;

import java.util.List;

/**
 * Finds the passages of the library that answer a query, inside a scope and one embedding space.
 *
 * <ul>
 *   <li>{@link #vector}: nearest chunks by cosine distance in the space's HNSW index;</li>
 *   <li>{@link #fullText}: chunks that contain the words of the query ({@code websearch_to_tsquery}, accents and case
 *       ignored, any language);</li>
 *   <li>{@link #hybrid}: both, fused by reciprocal rank ({@code 1 / (60 + rank)} per leg).</li>
 * </ul>
 *
 * Only books that are ready for questions in the space are searched (every chunk embedded there), and never a chunk
 * outside the scope. Results are in descending score order.
 */
public interface PassageSearch {

    /** Nearest passages to a vector of the space's size. @throws IllegalArgumentException on another size */
    List<Passage> vector(PassageScope scope, float[] queryVector, SearchOptions options);

    /** Nearest passages to a text, embedded as a query in the space's model. */
    List<Passage> vector(PassageScope scope, String queryText, SearchOptions options);

    List<Passage> fullText(PassageScope scope, String queryText, SearchOptions options);

    /** The text is embedded once (as a query) and searched in both legs. */
    List<Passage> hybrid(PassageScope scope, String queryText, SearchOptions options);

    /** Hybrid search with a vector that the caller already has for the text. */
    List<Passage> hybrid(PassageScope scope, String queryText, float[] queryVector, SearchOptions options);
}
