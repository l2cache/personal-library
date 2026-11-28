package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.internal.PrintedPageFitter.PageCandidates;

import org.junit.jupiter.api.Test;

class PrintedPageFitterTest {

    /** Candidates for pages {@code from..to} (PDF pages) numbered {@code page - offset}. */
    private static List<PageCandidates> arabic(int from, int to, int offset) {
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = from; p <= to; p++) {
            pages.add(new PageCandidates(p, List.of(Integer.toString(p - offset))));
        }
        return pages;
    }

    @Test
    void aRunWithConstantOffsetLabelsItsPagesAndLeavesTheRestUnlabelled() {
        List<String> labels = PrintedPageFitter.fit(arabic(5, 20, 4), 22);

        assertThat(labels).hasSize(22);
        assertThat(labels.subList(0, 4)).containsOnlyNulls();
        assertThat(labels.get(4)).isEqualTo("1");
        assertThat(labels.get(19)).isEqualTo("16");
        assertThat(labels.subList(20, 22)).containsOnlyNulls();
    }

    @Test
    void romanFrontMatterAndArabicBodyAreTwoRuns() {
        List<PageCandidates> pages = new ArrayList<>();
        String[] roman = {"i", "ii", "iii", "iv", "v", "vi", "vii"};
        for (int i = 0; i < roman.length; i++) {
            pages.add(new PageCandidates(i + 1, List.of(roman[i])));
        }
        pages.addAll(arabic(8, 17, 7));

        List<String> labels = PrintedPageFitter.fit(pages, 17);

        assertThat(labels.subList(0, 7)).containsExactly("i", "ii", "iii", "iv", "v", "vi", "vii");
        assertThat(labels.get(7)).isEqualTo("1");
        assertThat(labels.get(16)).isEqualTo("10");
    }

    @Test
    void upperCaseRomanKeepsItsCase() {
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = 1; p <= 6; p++) {
            pages.add(new PageCandidates(p, List.of(PrintedPageFitter.toRoman(p))));
        }
        assertThat(PrintedPageFitter.fit(pages, 6)).containsExactly("I", "II", "III", "IV", "V", "VI");
    }

    @Test
    void unnumberedPagesInsideARunGetTheirLabelButLargeGapsSplitTheRun() {
        List<PageCandidates> pages = new ArrayList<>(arabic(1, 6, 0));
        pages.addAll(arabic(9, 12, 0)); // pages 7 and 8 unnumbered: a gap of 3 pages from 6 to 9 stays in the run
        List<String> labels = PrintedPageFitter.fit(pages, 12);
        assertThat(labels.get(6)).isEqualTo("7");
        assertThat(labels.get(7)).isEqualTo("8");

        // 30 unnumbered pages, then a second run that is too short on its own (4 pages): stays unlabelled
        List<PageCandidates> far = new ArrayList<>(arabic(1, 6, 0));
        far.addAll(arabic(40, 43, 0));
        List<String> farLabels = PrintedPageFitter.fit(far, 43);
        assertThat(farLabels.get(10)).isNull();
        assertThat(farLabels.get(41)).isNull();
        assertThat(farLabels.get(5)).isEqualTo("6");
    }

    @Test
    void anOffsetShiftStartsANewRunAndGapsBetweenRunsStayNull() {
        // pages 1-8 numbered 1-8, pages 9-11 are an unnumbered plate section, pages 12-20 continue at 13 (offset -1)
        List<PageCandidates> pages = new ArrayList<>(arabic(1, 8, 0));
        for (int p = 12; p <= 20; p++) {
            pages.add(new PageCandidates(p, List.of(Integer.toString(p + 1))));
        }
        List<String> labels = PrintedPageFitter.fit(pages, 20);

        assertThat(labels.get(7)).isEqualTo("8");
        assertThat(labels.subList(8, 11)).containsOnlyNulls();
        assertThat(labels.get(11)).isEqualTo("13");
        assertThat(labels.get(19)).isEqualTo("21");
    }

    @Test
    void aPlateSectionBetweenTwoRunsWithTheSameOffsetIsBridged() {
        // pages 9-29 are unnumbered plates; the numbering continues at 30 with the same offset on both sides
        List<PageCandidates> pages = new ArrayList<>(arabic(1, 8, 0));
        pages.addAll(arabic(30, 40, 0));

        List<String> labels = PrintedPageFitter.fit(pages, 40);

        assertThat(labels.get(8)).isEqualTo("9");
        assertThat(labels.get(28)).isEqualTo("29");
        assertThat(labels).doesNotContainNull();
    }

    @Test
    void aGapWithAContradictingNumberIsNotBridged() {
        List<PageCandidates> pages = new ArrayList<>(arabic(1, 8, 0));
        pages.add(new PageCandidates(15, List.of("99"))); // a number that does not fit either side
        pages.addAll(arabic(30, 40, 0));

        List<String> labels = PrintedPageFitter.fit(pages, 40);

        assertThat(labels.get(7)).isEqualTo("8");
        assertThat(labels.subList(8, 29)).containsOnlyNulls();
        assertThat(labels.get(29)).isEqualTo("30");
    }

    @Test
    void aGapBetweenRunsWithDifferentOffsetsIsNeverBridged() {
        List<PageCandidates> pages = new ArrayList<>(arabic(1, 8, 0));
        pages.addAll(arabic(30, 40, 4)); // numbering restarted somewhere in the gap

        List<String> labels = PrintedPageFitter.fit(pages, 40);

        assertThat(labels.subList(8, 29)).containsOnlyNulls();
    }

    @Test
    void footnoteNumbersNextToTheRealFooterDoNotPoisonTheLabels() {
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = 1; p <= 20; p++) {
            // the footer number, plus a footnote reference "p. <n>" and the footnote's own marker that vary per page
            pages.add(new PageCandidates(p, List.of(Integer.toString(p + 10), Integer.toString(107 + p * 7),
                    Integer.toString(1 + p % 3))));
        }

        List<String> labels = PrintedPageFitter.fit(pages, 20);

        assertThat(labels.get(0)).isEqualTo("11");
        assertThat(labels.get(19)).isEqualTo("30");
        assertThat(labels).doesNotContainNull();
    }

    @Test
    void twoPageSpreadsWithBothNumbersInTheMarginAreLeftUnlabelledNotMislabelled() {
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = 1; p <= 12; p++) { // PDF page p holds printed pages 2p-1 and 2p
            pages.add(new PageCandidates(p, List.of(Integer.toString(2 * p), Integer.toString(2 * p - 1))));
        }

        List<String> labels = PrintedPageFitter.fit(pages, 12);

        assertThat(labels).containsOnlyNulls();
    }

    @Test
    void scatteredNoiseDoesNotProduceLabels() {
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = 1; p <= 30; p++) {
            pages.add(new PageCandidates(p, List.of(Integer.toString(p * 7 % 23 + 100))));
        }
        assertThat(PrintedPageFitter.fit(pages, 30)).containsOnlyNulls();
    }

    @Test
    void runsOfFewerThanFivePagesAreRejected() {
        assertThat(PrintedPageFitter.fit(arabic(1, 4, 0), 10)).containsOnlyNulls();
        assertThat(PrintedPageFitter.fit(arabic(1, 5, 0), 10).get(4)).isEqualTo("5");
    }

    @Test
    void headerAndFooterCandidatesOfOnePageCompeteByRunStrength() {
        // the footer carries the page number, the header a chapter number that is the same on every page
        List<PageCandidates> pages = new ArrayList<>();
        for (int p = 1; p <= 10; p++) {
            pages.add(new PageCandidates(p, List.of("3", Integer.toString(p))));
        }
        assertThat(PrintedPageFitter.fit(pages, 10)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
    }

    @Test
    void romanNumeralConversionRoundTrips() {
        for (int value : new int[] {1, 4, 9, 14, 40, 90, 400, 1994, 3999}) {
            assertThat(PrintedPageFitter.fromRoman(PrintedPageFitter.toRoman(value))).isEqualTo(value);
        }
        assertThat(PrintedPageFitter.fromRoman("ABC")).isZero();
    }
}
