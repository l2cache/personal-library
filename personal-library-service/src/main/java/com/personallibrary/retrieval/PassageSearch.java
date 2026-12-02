package com.personallibrary.retrieval;

import java.util.List;

/**
 * Finds the passages of the library that answer a query, inside a scope and one embedding space.
 *
 * <ul>
 *   <li>{@link #vector}: nearest chunks by cosine distance in the space's HNSW index;</li>
 *   <li>{@link #fullText}: chunks that contain the words of the query ({@code websearch_to_tsquery}, accents and case
 *       ignored, any language);</li>
 *   <li>{@link #hybrid}: the candidate pool of both: the best passages of the vector leg and of the full-text leg, each
 *       once, ordered by their cosine similarity to the query ({@code UnionPool}); the legs gather, they do not rank.</li>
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

    /**
     * The text is embedded once (as a query) and searched in both legs. The result is the candidate pool of
     * {@code options.candidates()} passages (by default the best 40 of the vector leg and the best 20 of the full-text
     * leg, each passage once), ordered by cosine similarity to the query, which is also each passage's score; at most
     * {@code options.limit()} of them.
     */
    List<Passage> hybrid(PassageScope scope, String queryText, SearchOptions options);

    /** Hybrid search with a vector that the caller already has for the text. */
    List<Passage> hybrid(PassageScope scope, String queryText, float[] queryVector, SearchOptions options);

    /**
     * The cosine similarity to the query of the chunks with these ids in the options' space (1 minus the cosine distance;
     * the same number the vector leg reports). A chunk without a vector in the space is absent from the result. One
     * statement for all ids. The ids are not checked against a scope: they come from a search in it.
     */
    java.util.Map<java.util.UUID, Double> similarities(float[] queryVector, SearchOptions options,
            java.util.Collection<java.util.UUID> chunkIds);

    /**
     * The chunks with these ids that lie inside the scope (a chunk outside it is not returned, whatever the ids say), in
     * reading order. The score of a passage is 0: nothing was ranked.
     */
    List<Passage> chunks(PassageScope scope, java.util.Collection<java.util.UUID> chunkIds);

    /**
     * The chunks of one book whose own text starts in {@code [charStart, charEnd)} (code points of the text generation of the
     * scope) and that lie inside the scope, in reading order, {@code offset} chunks skipped, at most {@code limit}.
     */
    List<Passage> span(PassageScope scope, java.util.UUID bookId, long charStart, long charEnd, int offset, int limit);
}
