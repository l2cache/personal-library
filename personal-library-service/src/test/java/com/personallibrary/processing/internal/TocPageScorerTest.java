package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.processing.internal.TocPageScorer.Page;

import org.junit.jupiter.api.Test;

class TocPageScorerTest {

    private static String prose(int page) {
        return String.join("\n", TestBooks.prose(page));
    }

    private static String contents(boolean heading, int first, int entries) {
        return String.join("\n", TestBooks.contents(heading, first, entries));
    }

    private static List<Page> pages(int count, int contentsFrom, int contentsTo) {
        List<Page> pages = new ArrayList<>();
        for (int p = 1; p <= count; p++) {
            boolean toc = p >= contentsFrom && p <= contentsTo;
            pages.add(new Page(p, toc ? contents(p == contentsFrom, (p - contentsFrom) * 14 + 1, 14) : prose(p)));
        }
        return pages;
    }

    @Test
    void findsContentsAtTheFront() {
        var result = TocPageScorer.score(pages(40, 3, 4));

        assertThat(result.ranked()).hasSize(1);
        assertThat(result.best().fromPage()).isEqualTo(3);
        assertThat(result.best().toPage()).isEqualTo(4);
        assertThat(result.ambiguous()).isFalse();
    }

    @Test
    void findsContentsAtTheBack() {
        var result = TocPageScorer.score(pages(40, 38, 40));

        assertThat(result.best().fromPage()).isEqualTo(38);
        assertThat(result.best().toPage()).isEqualTo(40);
        assertThat(result.best().score()).isGreaterThanOrEqualTo(TocPageScorer.DECISIVE_SCORE);
    }

    @Test
    void findsNothingInProse() {
        var result = TocPageScorer.score(pages(40, 100, 100));

        assertThat(result.ranked()).isEmpty();
        assertThat(result.best()).isNull();
        assertThat(result.ambiguous()).isFalse();
    }

    @Test
    void anIndexPageIsNotAContentsPage() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            lines.add("aggregate, " + (i + 3) + ", " + (i + 40));
            lines.add("term number " + i + ", " + (i * 3 + 7));
        }
        var result = TocPageScorer.score(List.of(new Page(1, String.join("\n", lines))));

        assertThat(result.ranked()).isEmpty();
    }

    @Test
    void twoEquallyGoodRunsAreAmbiguousAndTheEarlierIsFirst() {
        List<Page> pages = new ArrayList<>(pages(40, 3, 3));
        pages.addAll(List.of(new Page(70, contents(true, 1, 14))));

        var result = TocPageScorer.score(pages);

        assertThat(result.ranked()).extracting(Candidate::fromPage).containsExactly(3, 70);
        assertThat(result.ambiguous()).isTrue();
    }

    @Test
    void aWeakRunBelowTheDecisiveScoreIsAmbiguous() {
        // leaders but no heading: 0.45 * 1.0 + 0.1 = 0.55
        var result = TocPageScorer.score(List.of(new Page(5, contents(false, 1, 14))));

        assertThat(result.ranked()).hasSize(1);
        assertThat(result.best().score()).isLessThan(TocPageScorer.DECISIVE_SCORE);
        assertThat(result.ambiguous()).isTrue();
    }

    @Test
    void headingInAnotherLanguageCounts() {
        var result = TocPageScorer.score(List.of(new Page(2, "Inhaltsverzeichnis\n"
                + contents(false, 1, 12))));

        assertThat(result.best().score()).isGreaterThanOrEqualTo(TocPageScorer.DECISIVE_SCORE);
    }

    @Test
    void pagesThatAreNotNeighboursNeverJoin() {
        var result = TocPageScorer.score(List.of(new Page(40, contents(true, 1, 14)),
                new Page(41, contents(false, 15, 14))));

        // consecutive page numbers join even across the window boundary only when they really are neighbours
        assertThat(result.ranked()).hasSize(1);
        assertThat(result.best().toPage()).isEqualTo(41);
    }
}
