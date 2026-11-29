package com.personallibrary.conversation;

import java.time.Instant;
import java.util.List;

import com.personallibrary.processing.HighlightService;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Where the supporting span of a citation is drawn: rectangles per page, computed once and stored with the citation, so
 * following the citation needs only PostgreSQL (the PDF is then only displayed by the reader).
 *
 * <p>Rectangles are fractions (0..1) of the page crop box as displayed: the page's own rotation applied, origin at the
 * top-left corner, x to the right, y downwards. They do not depend on the zoom of the reader or on the text generation
 * of the book, so they stay valid when the book's text is extracted again.
 *
 * @param status            how the span was found
 * @param textGeneration    the text generation the character range belongs to; null when it was not located
 * @param charStart         the span in that generation (code points, page furniture included); null when not located
 * @param charEnd           end of the span, exclusive
 * @param pages             the pages that hold the span, in page order, each with one rectangle per visual line; empty
 *                          when {@code status} is {@code NOT_LOCATED}
 * @param checkedGeneration the active text generation of the book when this was computed: a span that could not be
 *                          located is looked for again when the book's text changes
 * @param partial           some page of the span was left out because its characters could not be matched to the glyphs
 *                          of the PDF: the passage is marked only in part
 * @param reason            why {@code NOT_LOCATED}: NO_TEXT, NOT_FOUND, NOT_ALIGNED or PDF_UNREADABLE; null otherwise
 * @param algorithm         the {@link HighlightService#ALGORITHM_VERSION} that made this; a stored result of another
 *                          version is computed again
 * @param computedAt        when this was computed
 */
public record CitationHighlight(Status status, @Schema(nullable = true) Long textGeneration,
        @Schema(nullable = true) Long charStart, @Schema(nullable = true) Long charEnd,
        List<HighlightService.HighlightPage> pages, @Schema(nullable = true) Long checkedGeneration, boolean partial,
        @Schema(nullable = true) String reason, int algorithm, @Schema(nullable = true) Instant computedAt) {

    /**
     * LOCATED: the span of the citation, in the text generation it was made from. RELOCATED: that generation is gone (or
     * the stored range did not hold the cited text) and the span was found again in the current text through the stored
     * anchor. NOT_LOCATED: neither; the reader shows the page and says so.
     */
    public enum Status {
        LOCATED, RELOCATED, NOT_LOCATED
    }

    public CitationHighlight {
        pages = List.copyOf(pages);
    }

    public static CitationHighlight notLocated(Long checkedGeneration, String reason) {
        return new CitationHighlight(Status.NOT_LOCATED, null, null, null, List.of(), checkedGeneration, false, reason,
                HighlightService.ALGORITHM_VERSION, Instant.now());
    }
}
