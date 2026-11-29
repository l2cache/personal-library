package com.personallibrary.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.knowledge.SectionSummaries.Level;
import com.personallibrary.knowledge.SectionSummaries.SectionSummary;

import org.junit.jupiter.api.Test;

/** A whole-book selection stays within {@link SectionSummaries#MAX_SELECTED}, whatever the shape of the outline. */
class SectionSummariesCapTest {

    private static SectionSummary summary(Level level, int n) {
        return new SectionSummary(level, true, level == Level.BOOK ? null : UUID.randomUUID(), level + " " + n, "path",
                level == Level.BOOK ? null : (long) n * 100, level == Level.BOOK ? null : (long) n * 100 + 50, "text",
                List.of(UUID.randomUUID()), 1, 1);
    }

    @Test
    void aFlatOutlineWithHundredsOfLeavesGivesTheBookAndAnEvenSampleOfLeaves() {
        List<SectionSummary> all = new ArrayList<>();
        all.add(summary(Level.BOOK, 0));
        for (int i = 1; i <= 300; i++) {
            all.add(summary(Level.LEAF, i));
        }

        List<SectionSummary> chosen = SectionSummaries.capped(all);

        assertThat(chosen).hasSize(SectionSummaries.MAX_SELECTED);
        assertThat(chosen.get(0).level()).isEqualTo(Level.BOOK);
        assertThat(chosen.stream().filter(s -> s.level() == Level.LEAF).map(SectionSummary::charStart).toList())
                .isSorted();
        long last = chosen.get(chosen.size() - 1).charStart();
        assertThat(last).as("the sample reaches the end of the book").isGreaterThan(250 * 100);
    }

    @Test
    void chaptersAreKeptBeforeLeaves() {
        List<SectionSummary> all = new ArrayList<>();
        all.add(summary(Level.BOOK, 0));
        for (int i = 1; i <= 12; i++) {
            all.add(summary(Level.CHAPTER, i));
        }
        for (int i = 13; i <= 200; i++) {
            all.add(summary(Level.LEAF, i));
        }

        List<SectionSummary> chosen = SectionSummaries.capped(all);

        assertThat(chosen).hasSize(SectionSummaries.MAX_SELECTED);
        assertThat(chosen.stream().filter(s -> s.level() == Level.CHAPTER)).hasSize(12);
        assertThat(chosen.stream().filter(s -> s.level() == Level.BOOK)).hasSize(1);
    }

    @Test
    void moreChaptersThanTheCapAreSpreadOverTheBookNotCutAfterTheFortieth() {
        List<SectionSummary> all = new ArrayList<>();
        all.add(summary(Level.BOOK, 0));
        for (int i = 1; i <= 60; i++) {
            all.add(summary(Level.CHAPTER, i));
        }

        List<SectionSummary> chosen = SectionSummaries.capped(all);

        assertThat(chosen).hasSize(SectionSummaries.MAX_SELECTED);
        assertThat(chosen.get(0).level()).isEqualTo(Level.BOOK);
        List<Long> starts = chosen.stream().filter(s -> s.level() == Level.CHAPTER).map(SectionSummary::charStart)
                .toList();
        assertThat(starts).hasSize(39).isSorted();
        assertThat(starts.get(0)).isEqualTo(100L);
        assertThat(starts.get(starts.size() - 1)).as("the spread reaches the end of the book").isGreaterThan(55 * 100L);
        assertThat(new SectionSummaries.Selection(chosen, all.size()).capped()).isTrue();
        assertThat(new SectionSummaries.Selection(chosen, all.size()).sectionsShown()).isEqualTo(39);
        assertThat(new SectionSummaries.Selection(chosen, all.size()).sectionsTotal()).isEqualTo(60);
    }

    @Test
    void aSelectionThatFitsIsNotCapped() {
        List<SectionSummary> all = List.of(summary(Level.BOOK, 0), summary(Level.CHAPTER, 1));

        SectionSummaries.Selection selection = new SectionSummaries.Selection(SectionSummaries.capped(all), all.size());

        assertThat(selection.capped()).isFalse();
        assertThat(selection.sectionsShown()).isEqualTo(1);
        assertThat(selection.sectionsTotal()).isEqualTo(1);
    }

    @Test
    void aSelectionWithinTheCapIsReturnedAsItIs() {
        List<SectionSummary> all = List.of(summary(Level.BOOK, 0), summary(Level.LEAF, 1), summary(Level.LEAF, 2));

        assertThat(SectionSummaries.capped(all)).isEqualTo(all);
    }
}
