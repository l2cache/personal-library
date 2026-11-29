package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

class CitationMarkerParserTest {

    private static final Set<String> LABELS = Set.of("P1", "P2", "P3");

    @Test
    void unknownLabelsAreDroppedAndReported() {
        ParsedAnswer answer = CitationMarkerParser.parse("The root guards the boundary [P1]. Another claim [P9].",
                LABELS, false);

        assertThat(answer.text()).isEqualTo("The root guards the boundary [P1]. Another claim.");
        assertThat(answer.unknownLabels()).containsExactly("P9");
        assertThat(answer.markers()).extracting(ParsedAnswer.Marker::label).containsExactly("P1");
    }

    @Test
    void severalMarkersAreOrderedAndOneGroupBecomesOneMarkerPerLabel() {
        ParsedAnswer answer = CitationMarkerParser.parse("First [P1][P3]. Second [P2, P3, P7]. Third [p1].", LABELS, false);

        assertThat(answer.text()).isEqualTo("First [P1][P3]. Second [P2][P3]. Third [P1].");
        assertThat(answer.markers()).extracting(ParsedAnswer.Marker::ordinal).containsExactly(1, 2, 3, 4, 5);
        assertThat(answer.markers()).extracting(ParsedAnswer.Marker::label)
                .containsExactly("P1", "P3", "P2", "P3", "P1");
        assertThat(answer.markers()).extracting(ParsedAnswer.Marker::sentence).containsExactly(0, 0, 1, 1, 2);
        assertThat(answer.unknownLabels()).containsExactly("P7");
        assertThat(answer.sentences().get(1).labels()).containsExactly("P2", "P3");
    }

    @Test
    void aMarkerAfterTheFullStopStaysWithItsSentence() {
        ParsedAnswer answer = CitationMarkerParser.parse("The root guards the boundary. [P1] A second claim follows.",
                LABELS, false);

        assertThat(answer.sentences()).hasSize(2);
        assertThat(answer.sentences().get(0).labels()).containsExactly("P1");
        assertThat(answer.sentences().get(0).claim()).isEqualTo("The root guards the boundary.");
        assertThat(answer.sentences().get(1).labels()).isEmpty();
    }

    @Test
    void generalKnowledgeSpansAreKeptWhereAllowedAndMarkTheirSentences() {
        ParsedAnswer answer = CitationMarkerParser.parse(
                "The book says this [P1]. <gk>Everyone knows that.</gk> And from the book [P2].", LABELS, true);

        assertThat(answer.text()).contains("<gk>Everyone knows that.</gk>");
        assertThat(answer.sentences()).hasSize(3);
        assertThat(answer.sentences().get(0).generalKnowledge()).isFalse();
        assertThat(answer.sentences().get(1).generalKnowledge()).isTrue();
        assertThat(answer.sentences().get(2).generalKnowledge()).isFalse();
    }

    @Test
    void unbalancedTagsAreRepairedAndStrictModeRemovesThem() {
        ParsedAnswer open = CitationMarkerParser.parse("<gk>An open span without an end", LABELS, true);
        ParsedAnswer stray = CitationMarkerParser.parse("A stray end</gk> and <gk><gk>doubled</gk>.", LABELS, true);
        ParsedAnswer strict = CitationMarkerParser.parse("A claim <gk>in tags</gk> [P1].", LABELS, false);

        assertThat(open.text()).isEqualTo("<gk>An open span without an end</gk>");
        assertThat(stray.text()).isEqualTo("A stray end and <gk>doubled</gk>.");
        assertThat(strict.text()).isEqualTo("A claim in tags [P1].");
        assertThat(strict.sentences().get(0).generalKnowledge()).isFalse();
    }

    @Test
    void anAnswerWithoutMarkersHasNoCitations() {
        ParsedAnswer answer = CitationMarkerParser.parse("Nothing to cite here.\n\n- a list item\n- another", LABELS, false);

        assertThat(answer.markers()).isEmpty();
        assertThat(answer.sentences()).extracting(ParsedAnswer.AnswerSentence::claim)
                .containsExactly("Nothing to cite here.", "- a list item", "- another");
    }

    @Test
    void abbreviationsAndDecimalsDoNotEndASentence() {
        ParsedAnswer answer = CitationMarkerParser.parse("See Fig. 3.5 for e.g. the root. Next one.", LABELS, false);

        assertThat(answer.sentences()).extracting(ParsedAnswer.AnswerSentence::claim)
                .containsExactly("See Fig. 3.5 for e.g. the root.", "Next one.");
    }
}
