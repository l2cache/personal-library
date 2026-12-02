package com.personallibrary.retrieval;

import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;

/**
 * A passage found by a search: a chunk with its place in the book. {@code charStart}..{@code charEnd} is the whole
 * text of the chunk, {@code coreStart}..{@code charEnd} the part that is the passage's own (the text before it repeats
 * the end of the previous chunk); highlights and citations use the core. Offsets are code points of the text
 * generation the chunks were cut from.
 *
 * @param score       what the ranking gave: cosine similarity (vector and hybrid: the pool's order, also of a passage
 *                    only the full-text leg found), {@code ts_rank_cd} (full text) or, for a passage the reranker
 *                    scored, its relevance score; only comparable within one result list
 * @param textGeneration the generation of the book text the offsets refer to, read in the same statement as the chunk
 * @param vectorRank  1-based rank in the vector leg, null when the passage was not in it
 * @param textRank    1-based rank in the full-text leg, null when the passage was not in it
 */
public record Passage(UUID chunkId, UUID bookId, UUID sectionId, Kind sectionKind, String sectionTitle,
        String headingPath, String text, long charStart, long coreStart, long charEnd, int pageStart, int pageEnd,
        String labelStart, String labelEnd, int ordinal, double score, Integer vectorRank, Integer textRank,
        long textGeneration) {

    /** The same passage with another score (the reranker's, which replaces the similarity). */
    public Passage withScore(double newScore) {
        return new Passage(chunkId, bookId, sectionId, sectionKind, sectionTitle, headingPath, text, charStart, coreStart,
                charEnd, pageStart, pageEnd, labelStart, labelEnd, ordinal, newScore, vectorRank, textRank,
                textGeneration);
    }
}
