package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import com.personallibrary.conversation.AnswerReport.UnsourcedSentence;
import com.personallibrary.conversation.GroundingMode;

import org.junit.jupiter.api.Test;

/** Which sentences of an answer state something without saying where it comes from. */
class UnsourcedSentencesTest {

    private static List<UnsourcedSentence> unsourced(String text, GroundingMode mode) {
        return AnswerComposer.unsourced(CitationMarkerParser.parse(text, Set.of("P1", "P2"), true), mode);
    }

    @Test
    void aStatementWithNeitherMarkerNorGeneralKnowledgeIsReportedWithItsPosition() {
        String text = "The book says so [P1]. Everyone also knows this other thing well. <gk>Beyond the books.</gk>";

        List<UnsourcedSentence> found = unsourced(text, GroundingMode.LIBRARY_FIRST);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).text()).isEqualTo("Everyone also knows this other thing well.");
        assertThat(text.substring(found.get(0).start(), found.get(0).end())).isEqualTo(found.get(0).text());
    }

    @Test
    void markedSentencesGeneralKnowledgeAndSentencesThatStateNothingAreNotReported() {
        String text = """
                ## What the books say
                The book says so [P1].
                Here is what follows:
                <gk>General knowledge needs no source.</gk>
                Does it?
                Short one.
                """;

        assertThat(unsourced(text, GroundingMode.GENERAL)).isEmpty();
    }

    @Test
    void aMarkerOnALineOfItsOwnBelongsToTheSentenceBeforeIt() {
        String text = "The aggregate root keeps the boundary consistent\n[P2]\n";

        assertThat(unsourced(text, GroundingMode.LIBRARY_FIRST)).isEmpty();
    }

    @Test
    void aStrictAnswerHasTheClaimCheckInsteadAndIsNotListedHere() {
        assertThat(unsourced("A statement with no marker at all, plainly.", GroundingMode.STRICT_LIBRARY)).isEmpty();
    }

    @Test
    void aMarkerThatWasDroppedBecauseItsLabelDoesNotExistLeavesTheSentenceUnsourced() {
        String text = "The book says something about this subject [P9].";

        List<UnsourcedSentence> found = unsourced(text, GroundingMode.LIBRARY_FIRST);

        assertThat(found).hasSize(1);
    }
}
