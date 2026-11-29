package com.personallibrary.conversation.internal;

import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;

import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.CitationHighlight;
import com.personallibrary.conversation.CitationHighlight.Status;
import com.personallibrary.processing.HighlightService;
import com.personallibrary.shared.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Computes the rectangles of a citation's supporting span. When the book still has the text generation the citation was
 * made from, the stored character range is used; when it was extracted again, the span is found in the current text
 * through the citation's anchor ({@link AnchorRelocator}). A span that cannot be found is stored as {@code NOT_LOCATED}
 * (and looked for again when the book's text changes), never guessed.
 */
@Component
public class CitationHighlighter {

    private static final Logger log = LoggerFactory.getLogger(CitationHighlighter.class);

    private final HighlightService highlights;

    CitationHighlighter(HighlightService highlights) {
        this.highlights = highlights;
    }

    /**
     * @return the highlight to store, or empty when it cannot be computed now for a reason that may pass (the PDF could
     *         not be read, the book is gone): the citation then stays without one and is tried again on the next read
     */
    public Optional<CitationHighlight> compute(Citation citation, CitationAnchor anchor) {
        try {
            Optional<Long> active = highlights.activeGeneration(citation.bookId());
            if (active.isEmpty()) {
                return Optional.of(CitationHighlight.notLocated(null));
            }
            long generation = active.get();
            if (citation.textGeneration() != null && citation.charStart() != null && citation.charEnd() != null
                    && citation.textGeneration() == generation) {
                return Optional.of(of(Status.LOCATED, generation, citation.charStart(), citation.charEnd(),
                        highlights.rectangles(citation.bookId(), generation, citation.charStart(), citation.charEnd()),
                        generation));
            }
            if (anchor == null) {
                return Optional.of(CitationHighlight.notLocated(generation));
            }
            Optional<HighlightService.ActiveText> text = highlights.activeText(citation.bookId());
            if (text.isEmpty()) {
                return Optional.of(CitationHighlight.notLocated(null));
            }
            Optional<AnchorRelocator.Found> found = AnchorRelocator.find(text.get().text(), anchor);
            if (found.isEmpty()) {
                return Optional.of(CitationHighlight.notLocated(text.get().generation()));
            }
            return Optional.of(of(Status.RELOCATED, text.get().generation(), found.get().start(), found.get().end(),
                    highlights.rectangles(citation.bookId(), text.get().generation(), found.get().start(),
                            found.get().end()), text.get().generation()));
        } catch (UncheckedIOException | ApiException e) {
            log.warn("The highlight of citation {} could not be computed now: {}", citation.id(), e.getMessage());
            return Optional.empty();
        }
    }

    /** Whether a stored highlight is out of date: a span that was not located, looked for in an older text. */
    public boolean stale(Citation citation) {
        CitationHighlight highlight = citation.highlight();
        if (highlight == null) {
            return true;
        }
        if (highlight.status() != Status.NOT_LOCATED) {
            return false;
        }
        try {
            return !java.util.Objects.equals(highlights.activeGeneration(citation.bookId()).orElse(null),
                    highlight.checkedGeneration());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static CitationHighlight of(Status status, long generation, long start, long end,
            HighlightService.Located located, long checked) {
        if (located.outcome() != HighlightService.Outcome.LOCATED) {
            return CitationHighlight.notLocated(checked);
        }
        List<CitationHighlight.Page> pages = located.pages().stream().map(p -> new CitationHighlight.Page(p.page(),
                p.rects().stream().map(r -> new CitationHighlight.Rect(r.x(), r.y(), r.width(), r.height()))
                        .toList())).toList();
        return new CitationHighlight(status, generation, start, end, pages, checked);
    }
}
