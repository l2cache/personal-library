package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.processing.internal.TocParseStage.Entry;

import org.junit.jupiter.api.Test;

class TocParserTest {

    private static Entry e(String title, String page) {
        return new Entry(title, 1, page);
    }

    @Test
    void theOverlapOfTwoBatchesIsMergedAway() {
        List<Entry> first = List.of(e("A", "1"), e("B", "2"), e("C", "3"));
        List<Entry> second = List.of(e("b", "2"), e("C", "3"), e("D", "4"));

        assertThat(TocParser.merge(first, second)).extracting(Entry::title).containsExactly("A", "B", "C", "D");
    }

    @Test
    void anEntryThatRepeatsTheOneBeforeItIsDroppedButADistantRepeatIsKept() {
        List<Entry> merged = TocParser.merge(List.of(e("Notes", "5"), e("Index", "9")),
                List.of(e("Index", "9"), e("Notes", "5")));

        assertThat(merged).extracting(Entry::title).containsExactly("Notes", "Index", "Notes");
    }

    @Test
    void nothingToMergeKeepsTheOtherSide() {
        assertThat(TocParser.merge(List.of(), List.of(e("A", "1")))).hasSize(1);
        assertThat(TocParser.merge(List.of(e("A", "1")), List.of())).hasSize(1);
    }
}
