package com.personallibrary.retrieval;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A passage a search returns, with everything a citation needs, so the caller looks nothing else up: the book (title,
 * authors, edition), the place in it (chapter, section, heading path with kinds), the pages (PDF and printed), the
 * character range in the text generation and the text itself. A passage is one chunk or several adjacent chunks of one
 * section merged into a coherent run (the overlap that adjacent chunks share is not repeated).
 *
 * <p>The evidence range for a highlight or a citation is {@code coreStart}..{@code charEnd}; the text before it (from
 * {@code charStart}) is the overlap the first chunk repeats from its predecessor, shown for context. All offsets are
 * Unicode code points of the book text of generation {@code textGeneration}.
 *
 * @param rank         1-based position in the result, in the order the search returns
 * @param chunkId      the best-ranked chunk of the passage
 * @param chunkIds     every chunk of the passage in reading order
 * @param hitChunks    how many of those chunks the search found itself (the others are neighbours added for context)
 * @param score        the cosine similarity (hybrid and vector), {@code ts_rank_cd} (full text) or, when the reranker
 *                     scored the passage, the reranker's relevance score, of the best chunk; comparable only within one result
 * @param vectorScore  cosine similarity of the best chunk to the query, whichever leg found it (a chunk only the full-text
 *                     leg found has it too, in a hybrid search); null in a full-text search
 * @param textScore    {@code ts_rank_cd} of the best chunk, null when it was not in the full-text leg
 * @param vectorRank   rank of the best chunk in the vector leg, null when not in it
 * @param textRank     rank of the best chunk in the full-text leg, null when not in it
 * @param pdfPageStart 1-based PDF page of the first character; {@code pdfPageEnd} of the last
 * @param printedPageStart printed page label of the first page, null when the book shows none ({@link Gap#NO_PRINTED_PAGE})
 * @param textGeneration the generation of the book text the offsets refer to, read in the same statement as the chunks
 * @param gaps         what a citation cannot say about this passage
 */
public record FoundPassage(
        int rank,
        UUID chunkId,
        List<UUID> chunkIds,
        int hitChunks,
        BookRef book,
        Place place,
        String text,
        long charStart,
        long coreStart,
        long charEnd,
        long textGeneration,
        int pdfPageStart,
        int pdfPageEnd,
        @Schema(nullable = true) String printedPageStart,
        @Schema(nullable = true) String printedPageEnd,
        double score,
        @Schema(nullable = true) Double vectorScore,
        @Schema(nullable = true) Double textScore,
        @Schema(nullable = true) Integer vectorRank,
        @Schema(nullable = true) Integer textRank,
        @Schema(nullable = true) RelevanceVerdict relevance,
        List<Gap> gaps) {

    public FoundPassage {
        chunkIds = List.copyOf(chunkIds);
        gaps = List.copyOf(gaps);
    }

    /** @param edition null when the book has none recorded ({@link Gap#NO_EDITION}) */
    public record BookRef(UUID id, String title, List<String> authors, @Schema(nullable = true) String edition) {
    }

    /**
     * Where the passage is in its book.
     *
     * @param sectionId    the section the passage's chunks belong to
     * @param chapterTitle the nearest chapter-like ancestor (part, chapter, appendix), or the section itself when it is
     *                     one; null when there is none ({@link Gap#NO_CHAPTER})
     * @param headingPath  the titles joined as stored with the chunk ("Part &gt; Chapter &gt; Section")
     * @param trail        the same path from the top with each section's kind; one step without a kind per title when
     *                     the section tree is not available
     */
    public record Place(UUID sectionId, String sectionTitle, @Schema(nullable = true) Kind sectionKind,
            @Schema(nullable = true) String chapterTitle, @Schema(nullable = true) Kind chapterKind,
            String headingPath, List<Step> trail) {
        public Place {
            trail = List.copyOf(trail);
        }
    }

    public record Step(String title, @Schema(nullable = true) Kind kind, int level) {
    }

    /**
     * The relevance filter's verdict on the passage's best chunk. Three outcomes: {@code RELEVANT}, {@code KEPT_ANYWAY}
     * (judged not relevant but kept to satisfy {@code minKept}) and {@code NOT_JUDGED} (the decision gave no usable
     * answer for this passage; it is kept unfiltered and {@code reason} says why).
     *
     * @param probability  the probability that the passage bears on the question; null when it was not judged
     * @param reason       why the passage could not be judged; null otherwise
     */
    public record RelevanceVerdict(@Schema(nullable = true) Double probability, Status status,
            @Schema(nullable = true) String reason) {

        public enum Status { RELEVANT, KEPT_ANYWAY, NOT_JUDGED }
    }

    /** What a citation cannot say about a passage. */
    public enum Gap {
        /** The book shows no printed page number there; only the PDF page is known. */
        NO_PRINTED_PAGE,
        /** No edition is recorded for the book. */
        NO_EDITION,
        NO_AUTHOR,
        /** The passage is not in a chapter (front matter, glossary, back matter or a synthetic section). */
        NO_CHAPTER,
        /** The section tree is not available, so the kinds of the path are unknown. */
        SECTION_KINDS_UNKNOWN
    }
}
