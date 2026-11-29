package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.CitationHighlight;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.HighlightService;

import org.junit.jupiter.api.Test;

/** Whatever goes wrong while computing a highlight leaves the citation without one and never throws. */
class CitationHighlighterTest {

    private static Citation citation(CitationHighlight highlight) {
        UUID book = UUID.randomUUID();
        return new Citation(UUID.randomUUID(), UUID.randomUUID(), 1, "P1", 0, null, book, null, "T", List.of(), null, null,
                null, null, "1", "1", 1, 1, 1L, 0L, 10L, "claim", "excerpt", List.of(), highlight,
                new CitationAnchor("span of the citation", "", "", "x"), Instant.now(), null);
    }

    @Test
    void anyFailureOfTheGeometryIsLoggedAndTheCitationStaysWithoutAHighlight() {
        HighlightService service = mock(HighlightService.class);
        when(service.activeGeneration(any())).thenReturn(Optional.of(1L));
        when(service.slice(any(), anyLong(), anyLong(), anyLong())).thenThrow(new IllegalStateException("boom"));
        when(service.activeText(any())).thenThrow(new IllegalStateException("boom"));
        CitationHighlighter highlighter = new CitationHighlighter(service, mock(BookIndex.class));
        Citation c = citation(null);

        assertThat(highlighter.compute(c, c.anchor())).isEmpty();
    }

    @Test
    void aFailureOfTheRectanglesOfOneBookDoesNotLoseTheOthers() {
        HighlightService service = mock(HighlightService.class);
        when(service.activeGeneration(any())).thenReturn(Optional.of(1L));
        when(service.slice(any(), anyLong(), anyLong(), anyLong())).thenReturn(Optional.empty());
        when(service.activeText(any())).thenReturn(Optional.empty());
        when(service.rectangles(any(), anyLong(), anyList())).thenThrow(new IllegalStateException("boom"));
        CitationHighlighter highlighter = new CitationHighlighter(service, mock(BookIndex.class));

        // no text at all for the second citation: a stored "not located", not an exception
        Citation c = citation(null);
        var results = highlighter.compute(List.of(new CitationHighlighter.Item(c, c.anchor())));

        assertThat(results.get(c.id()).highlight().status()).isEqualTo(CitationHighlight.Status.NOT_LOCATED);
    }

    @Test
    void aHighlightOfAnotherAlgorithmVersionIsStaleAndAPdfThatCouldNotBeReadIsRetriedLater() {
        HighlightService service = mock(HighlightService.class);
        when(service.activeGeneration(any())).thenReturn(Optional.of(1L));
        CitationHighlighter highlighter = new CitationHighlighter(service, mock(BookIndex.class));
        CitationHighlight old = new CitationHighlight(CitationHighlight.Status.LOCATED, 1L, 0L, 10L, List.of(), 1L, false,
                null, HighlightService.ALGORITHM_VERSION - 1, Instant.now());
        CitationHighlight current = new CitationHighlight(CitationHighlight.Status.LOCATED, 1L, 0L, 10L, List.of(), 1L,
                false, null, HighlightService.ALGORITHM_VERSION, Instant.now());
        CitationHighlight unreadableNow = new CitationHighlight(CitationHighlight.Status.NOT_LOCATED, null, null, null,
                List.of(), 1L, false, "PDF_UNREADABLE", HighlightService.ALGORITHM_VERSION, Instant.now());
        CitationHighlight unreadableLongAgo = new CitationHighlight(CitationHighlight.Status.NOT_LOCATED, null, null,
                null, List.of(), 1L, false, "PDF_UNREADABLE", HighlightService.ALGORITHM_VERSION,
                Instant.now().minusSeconds(7200));
        CitationHighlight notFoundSameText = CitationHighlight.notLocated(1L, "NOT_FOUND");
        CitationHighlight notFoundOlderText = CitationHighlight.notLocated(0L, "NOT_FOUND");

        assertThat(highlighter.stale(citation(null))).isTrue();
        assertThat(highlighter.stale(citation(old))).isTrue();
        assertThat(highlighter.stale(citation(current))).isFalse();
        assertThat(highlighter.stale(citation(unreadableNow))).isFalse();
        assertThat(highlighter.stale(citation(unreadableLongAgo))).isTrue();
        assertThat(highlighter.stale(citation(notFoundSameText))).isFalse();
        assertThat(highlighter.stale(citation(notFoundOlderText))).isTrue();
    }
}
