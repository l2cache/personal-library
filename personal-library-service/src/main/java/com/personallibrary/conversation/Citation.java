package com.personallibrary.conversation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A claim of an answer tied to the place that supports it, as a snapshot: everything is copied when the answer is made,
 * so a citation stays readable after the book is processed again and does not depend on the cache.
 *
 * @param messageId     the message the citation belongs to; null for a citation of a discovery run
 * @param ordinal       1-based position among the citations of the message; the n-th valid {@code [Pn]} marker of the
 *                      answer text is citation n
 * @param label         the passage label the answer cited ({@code P3})
 * @param markerStart   index in the answer text (UTF-16 units, as in a browser) of this citation's {@code [Pn]} marker;
 *                      -1 when unknown. The service owns marker positions: a reader draws the chip at this index
 * @param chunkId       the chunk the passage started with, null once that chunk was replaced
 * @param pdfPage       the PDF ("book") page where the supporting text starts; {@code pdfPageEnd} where it ends
 * @param printedPage   the printed label of that page, null when the book shows none ({@link CitationGap#NO_PRINTED_PAGE})
 * @param charStart     the supporting span in the text of generation {@code textGeneration} (code points); null when unknown
 * @param claim         the sentence of the answer the citation supports
 * @param excerpt       the supporting text as far as the book's excerpt policy permits it, else null
 * @param highlight     rectangles of the span on its pages ({@link CitationHighlight}); null only until they are computed,
 *                      which happens when the answer is completed and, for a citation made without them, when it is read
 * @param anchor        what is needed to find the span again in another text generation ({@link CitationAnchor});
 *                      stored, never sent
 * @param readerPath    the route that opens the book at the cited page with the span marked (see {@link #readerPath})
 */
public record Citation(UUID id, @Schema(nullable = true) UUID messageId, int ordinal, String label, int markerStart,
        @Schema(nullable = true) UUID chunkId,
        UUID bookId, @Schema(nullable = true) UUID sectionId, String title, List<String> authors,
        @Schema(nullable = true) String edition, @Schema(nullable = true) String chapterTitle,
        @Schema(nullable = true) String sectionTitle, @Schema(nullable = true) String headingPath,
        @Schema(nullable = true) String printedPage, @Schema(nullable = true) String printedPageEnd, int pdfPage,
        int pdfPageEnd, @Schema(nullable = true) Long textGeneration, @Schema(nullable = true) Long charStart,
        @Schema(nullable = true) Long charEnd, @Schema(nullable = true) String claim,
        @Schema(nullable = true) String excerpt, List<CitationGap> gaps,
        @Schema(nullable = true) CitationHighlight highlight,
        @JsonIgnore @Schema(hidden = true) CitationAnchor anchor, Instant createdAt, String readerPath) {

    public Citation {
        authors = List.copyOf(authors);
        gaps = List.copyOf(gaps);
        readerPath = readerPath(id, bookId, pdfPage, textGeneration, charStart, charEnd);
    }

    public Citation withHighlight(CitationHighlight highlight) {
        return new Citation(id, messageId, ordinal, label, markerStart, chunkId, bookId, sectionId, title, authors, edition,
                chapterTitle, sectionTitle, headingPath, printedPage, printedPageEnd, pdfPage, pdfPageEnd, textGeneration,
                charStart, charEnd, claim, excerpt, gaps, highlight, anchor, createdAt, readerPath);
    }

    /** The citation with its span and pages corrected (a stored range that did not hold the cited text). */
    public Citation withSpan(long charStart, long charEnd, int pdfPage, int pdfPageEnd, String printedPage,
            String printedPageEnd) {
        return new Citation(id, messageId, ordinal, label, markerStart, chunkId, bookId, sectionId, title, authors, edition,
                chapterTitle, sectionTitle, headingPath, printedPage, printedPageEnd, pdfPage, pdfPageEnd, textGeneration,
                charStart, charEnd, claim, excerpt, gaps, highlight, anchor, createdAt, readerPath);
    }

    /**
     * The route of the reader that opens this citation: the page, the span and the text generation it refers to, and
     * the citation itself. Only identifiers and numbers, so it stays valid after the container is recreated. Always
     * derived: whatever is passed for {@code readerPath} is replaced.
     */
    public static String readerPath(UUID id, UUID bookId, int pdfPage, Long textGeneration, Long charStart, Long charEnd) {
        StringBuilder path = new StringBuilder("/books/").append(bookId).append("/read?page=").append(pdfPage)
                .append("&citation=").append(id);
        if (charStart != null && charEnd != null && textGeneration != null) {
            path.append("&hl=").append(charStart).append('-').append(charEnd).append("&gen=").append(textGeneration);
        }
        return path.toString();
    }
}
