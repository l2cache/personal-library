package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.internal.SectionMapper.Entry;
import com.personallibrary.processing.internal.SectionMapper.Node;
import com.personallibrary.processing.internal.SectionMapper.PageFacts;

import org.junit.jupiter.api.Test;

class SectionMapperTest {

    /** A book of 100-character pages; headings maps a PDF page to the first line of its text; labels may be null. */
    private static final class Book {
        final List<PageFacts> facts = new ArrayList<>();
        final Map<Integer, String> texts = new HashMap<>();

        Book(int pages, Map<Integer, String> headings, java.util.function.IntFunction<String> label) {
            long offset = 0;
            for (int p = 1; p <= pages; p++) {
                String text = (headings.containsKey(p) ? headings.get(p) + "\n" : "") + "x".repeat(60);
                texts.put(p, text);
                long end = offset + text.codePointCount(0, text.length());
                facts.add(new PageFacts(p, offset, end, label.apply(p), SectionMapper.topOf(text)));
                offset = end + 1;
            }
        }

        SectionMapper.Result map(List<Entry> entries, boolean labelsUsable, Set<Integer> toc, OptionalInt tocFirst) {
            return SectionMapper.map(entries, facts, labelsUsable, texts::get, toc, tocFirst);
        }
    }

    private static Entry e(String title, int level, String printed) {
        return new Entry(title, level, printed, null);
    }

    @Test
    void contentsAtTheBackWithAnOffsetFromTheLabels() {
        // PDF page 3 is printed page 1; the contents are on the last two pages
        Book book = new Book(30, Map.of(3, "Chapter 1 Memory", 10, "Chapter 2 Attention", 20, "Index"),
                p -> p >= 3 && p <= 28 ? Integer.toString(p - 2) : null);

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Chapter 2 Attention", 1, "8"), e("Index", 1, "18")),
                true, Set.of(29, 30), OptionalInt.of(29));

        assertThat(result.nodes()).extracting(Node::pdfStart).containsExactly(3, 10, 20);
        assertThat(result.nodes()).extracting(Node::basis).containsOnly(PageBasis.LABEL);
        // the last section ends before the contents, not with the book
        Node index = result.nodes().get(2);
        assertThat(index.charEnd()).isEqualTo(book.facts.get(28).charStart());
        assertThat(index.pdfEnd()).isEqualTo(28);
        assertThat(result.nodes().get(0).charEnd()).isEqualTo(result.nodes().get(1).charStart());
    }

    @Test
    void missingLabelsAreFittedByOneOffsetFromTheHeadings() {
        Book book = new Book(30, Map.of(5, "Memory systems", 12, "Attention span", 20, "Language use"), p -> null);

        var result = book.map(List.of(e("Memory systems", 1, "1"), e("Attention span", 1, "8"),
                e("Language use", 1, "16")), false, Set.of(), OptionalInt.empty());

        assertThat(result.offset()).isEqualTo(4);
        assertThat(result.nodes()).extracting(Node::pdfStart).containsExactly(5, 12, 20);
        assertThat(result.nodes()).extracting(Node::basis).containsOnly(PageBasis.OFFSET);
    }

    @Test
    void nestedLevelsMakeATreeAndAParentIncludesItsChildren() {
        Book book = new Book(20, Map.of(2, "Part One", 3, "Chapter 1", 6, "Chapter 2", 12, "Part Two"),
                p -> Integer.toString(p));

        var result = book.map(List.of(e("Part One", 1, "2"), e("Chapter 1", 2, "3"), e("Chapter 2", 2, "6"),
                e("Part Two", 1, "12")), true, Set.of(), OptionalInt.empty());

        assertThat(result.nodes()).extracting(Node::depth).containsExactly(1, 2, 2, 1);
        assertThat(result.nodes()).extracting(Node::parent).containsExactly(-1, 0, 0, -1);
        Node part = result.nodes().get(0);
        assertThat(part.pdfStart()).isEqualTo(2);
        assertThat(part.charEnd()).isEqualTo(result.nodes().get(3).charStart());
        assertThat(result.nodes().get(2).charEnd()).isEqualTo(result.nodes().get(3).charStart());
    }

    @Test
    void anEntryWhoseNumberGoesBackwardsIsAGapNotAGuess() {
        Book book = new Book(30, Map.of(), p -> Integer.toString(p));

        var result = book.map(List.of(e("A", 1, "3"), e("B", 1, "25"), e("C", 1, "9"), e("D", 1, "12"),
                e("E", 1, "400")), true, Set.of(), OptionalInt.empty());

        // B (25) breaks the order of 3, 9, 12; E does not exist
        assertThat(result.nodes()).extracting(Node::pdfStart).containsExactly(3, null, 9, 12, null);
        assertThat(result.nodes().get(1).basis()).isEqualTo(PageBasis.UNRESOLVED);
        assertThat(result.nodes().get(1).charStart()).isNull();
        // the unresolved ones do not cut the ranges of the others
        assertThat(result.nodes().get(0).charEnd()).isEqualTo(result.nodes().get(2).charStart());
    }

    @Test
    void anEntryWithoutAPageIsFoundByItsTitleBetweenItsNeighbours() {
        Book book = new Book(30, Map.of(4, "Chapter One", 9, "Interlude about time", 15, "Chapter Two"),
                p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter One", 1, "4"), e("Interlude about time", 1, null),
                e("Chapter Two", 1, "15")), true, Set.of(), OptionalInt.empty());

        assertThat(result.nodes().get(1).pdfStart()).isEqualTo(9);
        assertThat(result.nodes().get(1).basis()).isEqualTo(PageBasis.HEADING);
    }

    @Test
    void theHeadingInsideAPageMovesTheStartAndTheNeighbourPageIsTried() {
        Book book = new Book(10, Map.of(5, "Chapter 7 Memory"), p -> Integer.toString(p));

        // the contents say page 4 but the heading is on page 5
        var result = book.map(List.of(e("Chapter 7 Memory", 1, "4")), true, Set.of(), OptionalInt.empty());

        assertThat(result.nodes().get(0).pdfStart()).isEqualTo(5);
    }

    @Test
    void findHeadingKeepsAChapterLabelLineWithItsTitle() {
        String text = "some words\nChapter 3\nMemory\nbody body";

        var found = SectionMapper.findHeading(text, "Memory", false);

        assertThat(found).hasValue("some words\n".length());
        assertThat(SectionMapper.findHeading(text, "Language", false)).isEmpty();
        // code points, not UTF-16 units
        assertThat(SectionMapper.findHeading("😀 x\nMemory", "Memory", false)).hasValue(4);
    }
}
