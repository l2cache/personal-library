package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.processing.internal.TocPageScorer.Page;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Contents headings in several forms and languages, headingless contents pages, brief versus detailed contents. */
class TocHeadingsTest {

    private static String entries(String heading, int first, int count, boolean numbered) {
        List<String> lines = new ArrayList<>();
        if (heading != null) {
            lines.add(heading);
        }
        for (int i = 0; i < count; i++) {
            int n = first + i;
            lines.add((numbered ? n + " " : "") + "Some chapter title number " + n + " ........ " + (10 + 12 * n));
        }
        return String.join("\n", lines);
    }

    private static List<Page> book(int pages, int tocPage, String tocText) {
        List<Page> result = new ArrayList<>();
        for (int p = 1; p <= pages; p++) {
            result.add(new Page(p, p == tocPage ? tocText : String.join("\n", TestBooks.prose(p))));
        }
        return result;
    }

    @ParameterizedTest
    @ValueSource(strings = {"Contents", "Table of Contents", "TABLE OF CONTENTS", "Brief Contents",
            "Detailed Contents", "Short Contents", "Full Contents", "Analytical Contents", "Contents in Brief",
            "Contents in Detail", "Inhalt", "Inhaltsverzeichnis", "Table des matières", "Sommaire", "Índice", "Indice",
            "Содержание", "Оглавление", "Зміст", "Spis treści", "Sumário", "Tabla de contenidos"})
    void everyHeadingFormIsRecognised(String heading) {
        var result = TocPageScorer.score(book(30, 4, entries(heading, 1, 14, false)));

        assertThat(result.ranked()).as(heading).hasSize(1);
        assertThat(result.best().fromPage()).isEqualTo(4);
        assertThat(result.best().score()).isGreaterThanOrEqualTo(TocPageScorer.SEED_SCORE);
    }

    @Test
    void aContentsPageWithoutAHeadingIsSeededByItsEntryShare() {
        var result = TocPageScorer.score(book(30, 5, entries(null, 1, 20, true)));

        assertThat(result.ranked()).hasSize(1);
        assertThat(result.best().fromPage()).isEqualTo(5);
        assertThat(result.best().entries()).isEqualTo(20);
    }

    @Test
    void aFewEntryLikeLinesWithoutAHeadingDoNotSeedAContentsPage() {
        String text = String.join("\n", TestBooks.prose(1)) + "\nSee Smith, p. 12\nChapter title 14\nFoo bar 15";

        assertThat(TocPageScorer.score(List.of(new Page(1, text))).ranked()).isEmpty();
    }

    @Test
    void theDetailedContentsIsPreferredOverTheBriefOneAndBothAreKept() {
        List<Page> pages = new ArrayList<>();
        for (int p = 1; p <= 40; p++) {
            String text = String.join("\n", TestBooks.prose(p));
            if (p == 3) {
                text = entries("Brief Contents", 1, 8, true);
            } else if (p == 5) {
                text = entries("Contents", 1, 30, false).replace("Some chapter title number 1 ", "1.1.1 Some chapter ");
            } else if (p == 6) {
                text = entries(null, 31, 30, false);
            }
            pages.add(new Page(p, text));
        }

        var result = TocPageScorer.score(pages);

        assertThat(result.ranked()).hasSize(2);
        assertThat(result.best().fromPage()).isEqualTo(5);
        assertThat(result.best().toPage()).isEqualTo(6);
        assertThat(result.ranked()).extracting(Candidate::fromPage).containsExactly(5, 3);
        assertThat(result.ranked().get(0).entries()).isGreaterThan(result.ranked().get(1).entries());
        assertThat(result.ambiguous()).as("four times the entries is a clear-cut choice").isFalse();
    }

    @Test
    void whenTheDetailedOneIsOnlySlightlyLongerTheChoiceIsMarkedAmbiguous() {
        List<Page> pages = new ArrayList<>();
        for (int p = 1; p <= 40; p++) {
            String text = String.join("\n", TestBooks.prose(p));
            if (p == 3) {
                text = entries("Contents in Brief", 1, 10, false);
            } else if (p == 20) {
                text = entries("Contents in Detail", 1, 16, false);
            }
            pages.add(new Page(p, text));
        }

        var result = TocPageScorer.score(pages);

        assertThat(result.ranked()).hasSize(2);
        assertThat(result.best().fromPage()).isEqualTo(20);
        assertThat(result.ambiguous()).isTrue();
    }
}
