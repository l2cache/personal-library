package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.processing.SectionTree.StartBasis;

import org.junit.jupiter.api.Test;

/** The chunk maximum holds for every script and for text that has no spaces or sentence ends. */
class ChunkerScriptsTest {

    private static final IndexingProperties CONFIG = new IndexingProperties(100, 140, 20, 0.15, 64, 40000);

    private static SectionBoundedChunker.Plan planOf(String text) {
        int[] cps = text.codePoints().toArray();
        Section only = new Section(UUID.randomUUID(), null, 0, 1, Kind.CHAPTER, KindBasis.DEFAULT, "Only", null, 1, 1,
                0L, (long) cps.length, PageBasis.OUTLINE, StartBasis.HEADING);
        SectionTree tree = new SectionTree(SectionTree.Source.OUTLINE, 1, "test", List.of(only));
        List<PageSpans.Page> pages = new ArrayList<>();
        pages.add(new PageSpans.Page(1, 0, cps.length, "1"));
        return SectionBoundedChunker.plan(tree, (s, e) -> new String(cps, (int) s, (int) (e - s)),
                new PageSpans(pages), CONFIG);
    }

    private static final String JA = "今日は天気がいいです";

    @Test
    void theMaximumHoldsForTextWithoutSpacesAndForSymbolRuns() {
        String cjk = JA.repeat(400);
        String cjkSentences = (JA + "。").repeat(300);
        String dots = "Chapter one " + ".".repeat(6000) + " 12";
        String emoji = "😀".repeat(2500);
        String thai = "สวัสดีครับ".repeat(500);
        String cyrillic = "Привет мир. ".repeat(600);
        String latinNoSpaces = "abcdefghij".repeat(3000);
        for (String text : List.of(cjk, cjkSentences, dots, emoji, thai, cyrillic, latinNoSpaces)) {
            SectionBoundedChunker.Plan plan = planOf(text);
            assertThat(plan.chunks()).isNotEmpty();
            assertThat(plan.chunks()).allSatisfy(
                    c -> assertThat(c.tokens()).isLessThanOrEqualTo(CONFIG.chunkMaxTokens()));
        }
    }

    @Test
    void cjkSentenceEndsAreBoundaries() {
        SectionBoundedChunker.Plan plan = planOf((JA + "。").repeat(300));
        assertThat(plan.chunks().size()).isGreaterThan(1);
        assertThat(plan.chunks()).allSatisfy(c -> assertThat(c.text().strip()).endsWith("。"));
    }

    @Test
    void estimatesAreHonestPerScript() {
        assertThat(TokenEstimator.estimate(JA)).isGreaterThanOrEqualTo(JA.length());
        assertThat(TokenEstimator.estimate("สวัสดี")).isGreaterThanOrEqualTo(6);
        assertThat(TokenEstimator.estimate("Привет")).isGreaterThanOrEqualTo(3);
        assertThat(TokenEstimator.estimate("😀😀")).isEqualTo(2);
    }
}
