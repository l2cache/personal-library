package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ComparedItem;
import com.personallibrary.conversation.Comparison.ItemSupport;

import org.junit.jupiter.api.Test;

/** The stored text of a comparison: what a reader of plain text (history, search, title) gets. */
class ComparisonTextTest {

    private static ComparedItem item(String id, String term, String text, ItemSupport support, String... labels) {
        return new ComparedItem(id, term, text, List.of(labels), List.of(), support, null);
    }

    private static Comparison.ComparedVoice voice(String key, String name, List<ComparedItem> definitions,
            List<ComparedItem> positions) {
        return new Comparison.ComparedVoice(key, name, List.of(new Comparison.ComparedBook(UUID.randomUUID(), "B")), 2,
                true, definitions, List.of(), List.of(), positions);
    }

    private static Comparison comparison(Comparison.ComparisonOutcome outcome, List<Comparison.ComparedVoice> voices) {
        return new Comparison(1, outcome, "Wie Aggregate wirken", Comparison.ComparisonTopicRelation.SAME_TOPIC,
                "Beide schreiben über Aggregate.", voices, List.of(), List.of(), List.of(),
                new Comparison.ComparisonCoverage(2, 2, 6, 5, List.of("Zed"), 1, List.of(), 0),
                new Comparison.ComparisonChecks(0, 0, 0, Comparison.ComparisonCheckStatus.SKIPPED, 0, 0, false, 0, 0, null,
                        0, 0, 0, Comparison.ComparisonCheckStatus.SKIPPED, null));
    }

    @Test
    void theTextHasStatementsAndNamesButNoEnglishHeadingsOrCoverageSentences() {
        Comparison c = comparison(Comparison.ComparisonOutcome.COMPARED, List.of(
                voice("A1", "Eva Autorin", List.of(item("A1.d1", "Aggregat", "Ein Aggregat ist eine Gruppe.", ItemSupport.SUPPORTED, "P1")),
                        List.of(item("A1.p1", null, "Die Wurzel schützt Invarianten", ItemSupport.SUPPORTED, "P2"))),
                voice("A2", "Max Autor", List.of(), List.of(item("A2.p1", null, "Tests prüfen Invarianten.", ItemSupport.SUPPORTED, "P3")))));

        ComparisonText.Rendered r = ComparisonText.render(c);

        assertThat(r.text()).contains("## Wie Aggregate wirken", "Beide schreiben über Aggregate.", "### Eva Autorin",
                "- Aggregat: Ein Aggregat ist eine Gruppe.[P1]", "- Die Wurzel schützt Invarianten.[P2]", "### Max Autor");
        assertThat(r.text()).doesNotContain("Definitions", "Positions", "Limitations", "Assumptions", "No relevant passage",
                "Disagreements", "####");
        assertThat(r.markers()).extracting(ComparisonText.MarkerRef::label).containsExactly("P1", "P2", "P3");
        assertThat(ComparisonText.ordinals(r.markers())).containsEntry("A2.p1", List.of(3));
    }

    @Test
    void anItemThatStayedUnsupportedIsMarkedInTheTextAndNoMarkerIsLost() {
        Comparison c = comparison(Comparison.ComparisonOutcome.COMPARED, List.of(
                voice("A1", "Eva Autorin", List.of(), List.of(item("A1.p1", null, "Das stimmt nicht.", ItemSupport.UNSUPPORTED, "P1"))),
                voice("A2", "Max Autor", List.of(), List.of(item("A2.p1", null, "Das stimmt.", ItemSupport.SUPPORTED, "P2")))));

        ComparisonText.Rendered r = ComparisonText.render(c);

        assertThat(r.text()).contains("- " + ComparisonText.UNSUPPORTED_MARK + "Das stimmt nicht.[P1]");
        assertThat(r.text()).contains("- Das stimmt.[P2]").doesNotContain("(⚠ not supported by its passage) Das stimmt.");
        assertThat(r.markers()).hasSize(2);
    }

    @Test
    void theCitationMarkersAreNotLiveWhenTheTextIsReadAsHistory() {
        Comparison c = comparison(Comparison.ComparisonOutcome.COMPARED, List.of(
                voice("A1", "Eva", List.of(), List.of(item("A1.p1", null, "Erste Aussage.", ItemSupport.SUPPORTED, "P1", "P2"))),
                voice("A2", "Max", List.of(), List.of(item("A2.p1", null, "Zweite Aussage.", ItemSupport.SUPPORTED, "P3")))));

        String history = CitationMarkerParser.claim(ComparisonText.render(c).text());

        assertThat(history).doesNotContain("[P").contains("Erste Aussage.", "Zweite Aussage.");
    }

    @Test
    void anAuthorWithoutStatementsIsShownByNameAndADash() {
        Comparison c = comparison(Comparison.ComparisonOutcome.INCOMPLETE, List.of(
                voice("A1", "Eva", List.of(), List.of(item("A1.p1", null, "Erste Aussage.", ItemSupport.SUPPORTED, "P1"))),
                voice("A2", "Max", List.of(), List.of())));

        String text = ComparisonText.render(c).text();

        assertThat(text).contains("No comparison could be made", "### Max\n\n—");
        assertThat(text).doesNotContain("Beide schreiben");
    }

    @Test
    void whenNothingWasFoundTheTextSaysSoAndHasNoMarkers() {
        ComparisonText.Rendered r = ComparisonText.render(comparison(Comparison.ComparisonOutcome.NOTHING_FOUND, List.of()));

        assertThat(r.text()).contains("nothing to compare");
        assertThat(r.markers()).isEmpty();
    }
}
