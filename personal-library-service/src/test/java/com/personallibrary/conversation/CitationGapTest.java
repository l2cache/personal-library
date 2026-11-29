package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.retrieval.FoundPassage.Gap;

import org.junit.jupiter.api.Test;

/** A citation says what it does not know instead of inventing it. */
class CitationGapTest {

    @Test
    void everyGapOfAPassageHasACitationGapOfTheSameName() {
        for (Gap gap : Gap.values()) {
            assertThat(CitationGap.of(gap).name()).isEqualTo(gap.name());
        }
        assertThat(CitationGap.values()).contains(CitationGap.EXCERPT_NOT_PERMITTED);
    }

    @Test
    void theReaderPathCarriesPageSpanGenerationAndCitationOnly() {
        UUID book = UUID.fromString("00000000-0000-7000-8000-000000000001");
        UUID id = UUID.fromString("00000000-0000-7000-8000-000000000002");

        assertThat(Citation.readerPath(id, book, 41, 3L, 1010L, 1500L)).isEqualTo("/books/" + book
                + "/read?page=41&citation=" + id + "&hl=1010-1500&gen=3");
        assertThat(Citation.readerPath(id, book, 41, null, null, null)).isEqualTo("/books/" + book
                + "/read?page=41&citation=" + id);
    }

    @Test
    void theReaderPathOfACitationIsAlwaysDerived() {
        UUID book = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        Citation citation = new Citation(id, UUID.randomUUID(), 1, "P1", 0, null, book, null, "T", List.of(), null, null,
                null, null, "23", null, 41, 41, 3L, 10L, 20L, null, null, List.of(), null, null, java.time.Instant.now(),
                "/somewhere/else");

        assertThat(citation.readerPath()).isEqualTo(Citation.readerPath(id, book, 41, 3L, 10L, 20L));
    }
}
