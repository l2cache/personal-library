package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.StartBasis;
import com.personallibrary.processing.internal.SectionMapper.Entry;
import com.personallibrary.processing.internal.SectionMapper.Node;
import com.personallibrary.processing.internal.SectionMapper.PageFacts;
import com.personallibrary.processing.internal.SectionMapper.Run;

import org.junit.jupiter.api.Test;

class SectionMapperTest {

    private static final String NL = "\n";

    /** A book of short pages; headings maps a PDF page to the lines that start its text; labels may be null. */
    static final class Book {
        final List<PageFacts> facts = new ArrayList<>();
        final Map<Integer, String> texts = new HashMap<>();
        final long end;

        Book(int pages, Map<Integer, String> headings, java.util.function.IntFunction<String> label) {
            long offset = 0;
            for (int p = 1; p <= pages; p++) {
                String text = (headings.containsKey(p) ? headings.get(p) + "\n" : "") + "x".repeat(60);
                texts.put(p, text);
                long pageEnd = offset + text.codePointCount(0, text.length());
                facts.add(new PageFacts(p, offset, pageEnd, label.apply(p), SectionMapper.topOf(text)));
                offset = pageEnd + 1;
            }
            end = facts.get(pages - 1).charEnd();
        }

        SectionMapper.Result map(List<Entry> entries, boolean labelsUsable, List<Run> contents) {
            return SectionMapper.map(entries, facts, labelsUsable, texts::get, contents, PageBasis.OUTLINE);
        }
    }

    private static Entry e(String title, int level, String printed) {
        return new Entry(title, level, printed, null);
    }

    /** The listed entries of a result, without the sections the mapper created. */
    static List<Node> entries(SectionMapper.Result result) {
        return result.nodes().stream().filter(n -> n.kind() == null).toList();
    }

    @Test
    void contentsAtTheBackWithAnOffsetFromTheLabels() {
        // PDF page 3 is printed page 1; the contents are on the last two pages
        Book book = new Book(30, Map.of(3, "Chapter 1 Memory", 10, "Chapter 2 Attention", 20, "Index"),
                p -> p >= 3 && p <= 28 ? Integer.toString(p - 2) : null);

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Chapter 2 Attention", 1, "8"),
                e("Index", 1, "18")), true, List.of(new Run(29, 30)));

        assertThat(entries(result)).extracting(Node::pdfStart).containsExactly(3, 10, 20);
        assertThat(entries(result)).extracting(Node::basis).containsOnly(PageBasis.LABEL);
        // the last section ends where the contents begin; the contents run to the end of the book
        Node index = entries(result).get(2);
        assertThat(index.charEnd()).isEqualTo(book.facts.get(28).charStart());
        assertThat(index.pdfEnd()).isEqualTo(28);
        assertThat(result.nodes()).extracting(Node::kind).containsExactly(Kind.FRONT_MATTER, null, null, null,
                Kind.CONTENTS);
        assertThat(result.nodes().get(0).charStart()).isZero();
        assertThat(result.nodes().get(0).charEnd()).isEqualTo(book.facts.get(2).charStart());
        assertThat(result.nodes().get(4).charEnd()).isEqualTo(book.end);
    }

    @Test
    void textAfterTheContentsPagesAtTheBackIsBackMatter() {
        Book book = new Book(30, Map.of(3, "Chapter 1 Memory", 10, "Chapter 2 Attention"),
                p -> p >= 3 ? Integer.toString(p - 2) : null);

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Chapter 2 Attention", 1, "8")), true,
                List.of(new Run(26, 27)));

        assertThat(result.nodes()).extracting(Node::kind).containsExactly(Kind.FRONT_MATTER, null, null,
                Kind.CONTENTS, Kind.BACK_MATTER);
        assertThat(result.nodes().get(4).charStart()).isEqualTo(book.facts.get(27).charStart());
        assertThat(result.nodes().get(4).charEnd()).isEqualTo(book.end);
    }

    @Test
    void frontContentsAreASectionBetweenTwoPiecesOfFrontMatter() {
        Book book = new Book(20, Map.of(6, "Chapter 1 Memory", 12, "Chapter 2 Attention"), p -> null);

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Chapter 2 Attention", 1, "7")), false,
                List.of(new Run(3, 3)));

        assertThat(result.nodes()).extracting(Node::kind).containsExactly(Kind.FRONT_MATTER, Kind.CONTENTS,
                Kind.FRONT_MATTER, null, null);
        assertThat(result.nodes().get(1).pdfStart()).isEqualTo(3);
        assertThat(result.nodes().get(2).pdfStart()).isEqualTo(4);
    }

    @Test
    void anUnlistedIndexAndBibliographyAreFoundByTheirHeading() {
        Book book = new Book(30, Map.of(3, "Chapter 1 Memory", 10, "Chapter 2 Attention", 26, "Bibliography",
                29, "Index"), p -> Integer.toString(p - 2));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Chapter 2 Attention", 1, "8")), true,
                List.of());

        assertThat(result.nodes()).extracting(Node::kind).containsExactly(Kind.FRONT_MATTER, null, null,
                Kind.BIBLIOGRAPHY, Kind.INDEX);
        assertThat(result.nodes().get(2).charEnd()).isEqualTo(book.facts.get(25).charStart());
        assertThat(result.nodes().get(3).pdfStart()).isEqualTo(26);
        assertThat(result.nodes().get(4).pdfStart()).isEqualTo(29);
    }

    @Test
    void anIndexThatTheContentsListIsNotCreatedTwice() {
        Book book = new Book(20, Map.of(3, "Chapter 1 Memory", 18, "Index"), p -> Integer.toString(p - 2));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1"), e("Index", 1, "16")), true, List.of());

        assertThat(result.nodes()).extracting(n -> n.entry().title()).containsExactly("Front matter",
                "Chapter 1 Memory", "Index");
    }

    @Test
    void missingLabelsAreFittedByOneOffsetFromTheHeadings() {
        Book book = new Book(30, Map.of(5, "Memory systems", 12, "Attention span", 20, "Language use"), p -> null);

        var result = book.map(List.of(e("Memory systems", 1, "1"), e("Attention span", 1, "8"),
                e("Language use", 1, "16")), false, List.of());

        assertThat(result.offset()).isEqualTo(4);
        assertThat(entries(result)).extracting(Node::pdfStart).containsExactly(5, 12, 20);
        assertThat(entries(result)).extracting(Node::basis).containsOnly(PageBasis.OFFSET);
    }

    @Test
    void aPrintedPageBetweenTwoLabelledPagesOfOneRunIsInterpolated() {
        // printed 24 and 26 are labelled (PDF pages 26 and 28), 25 is not: PDF page 27
        Book book = new Book(40, Map.of(27, "Chapter 9 Reasoning", 36, "Chapter 10 Judgement"),
                p -> p == 26 || p == 28 ? Integer.toString(p - 2) : p > 30 ? Integer.toString(p - 2) : null);

        var result = book.map(List.of(e("Chapter 9 Reasoning", 1, "25"), e("Chapter 10 Judgement", 1, "34")), true,
                List.of());

        assertThat(entries(result)).extracting(Node::pdfStart).containsExactly(27, 36);
        assertThat(entries(result).get(0).basis()).isEqualTo(PageBasis.INTERPOLATED);
        assertThat(entries(result).get(1).basis()).isEqualTo(PageBasis.LABEL);
    }

    @Test
    void interpolationNeverCrossesAnOffsetChange() {
        // labels 24 on PDF page 26 and 26 on PDF page 30: the pages in between are not one run, 25 is not guessed
        Book book = new Book(40, Map.of(), p -> p == 26 ? "24" : p == 30 ? "26" : null);

        var result = book.map(List.of(e("Alpha", 1, "24"), e("Beta", 1, "25"), e("Gamma", 1, "26")), true,
                List.of());

        assertThat(entries(result)).extracting(Node::pdfStart).containsExactly(26, null, 30);
    }

    @Test
    void severalSectionsOnOnePageSplitAtTheirHeadings() {
        String page = "Chapter 1 Memory\nSome words about memory.\nChapter 2 Attention\nWords about attention.";
        Book book = new Book(6, Map.of(3, page), p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "3"), e("Chapter 2 Attention", 1, "3")), true,
                List.of());

        List<Node> nodes = entries(result);
        long pageStart = book.facts.get(2).charStart();
        assertThat(nodes.get(0).charStart()).isEqualTo(pageStart);
        assertThat(nodes.get(1).charStart()).isEqualTo(pageStart + "Chapter 1 Memory\nSome words about memory.\n".length());
        assertThat(nodes.get(0).charEnd()).isEqualTo(nodes.get(1).charStart());
        assertThat(nodes.get(0).pdfStart()).isEqualTo(3);
        assertThat(nodes.get(1).pdfStart()).isEqualTo(3);
    }

    @Test
    void aSecondEntryOnTheSamePageWithoutAHeadingKeepsItsPageAndSharesIt() {
        Book book = new Book(6, Map.of(3, "Chapter 1 Memory"), p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "3"), e("Something not on the page", 1, "3"),
                e("Chapter 3", 1, "5")), true, List.of());

        List<Node> nodes = entries(result);
        assertThat(nodes).extracting(Node::pdfStart).containsExactly(3, 3, 5);
        assertThat(nodes).extracting(Node::startBasis).containsExactly(StartBasis.HEADING, StartBasis.SHARED,
                StartBasis.PAGE_START);
        // the earlier entry keeps the text; the later one is empty, where the earlier one ends
        assertThat(nodes.get(0).charEnd()).isGreaterThan(nodes.get(0).charStart());
        assertThat(nodes.get(1).charStart()).isEqualTo(nodes.get(0).charEnd()).isEqualTo(nodes.get(2).charStart());
        assertThat(nodes.get(1).charEnd()).isEqualTo(nodes.get(1).charStart());
    }

    @Test
    void anEntryWhosePageIsKnownIsPlacedAtThePageStartWhenItsHeadingIsNotFound() {
        Book book = new Book(6, Map.of(), p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "2"), e("Chapter 2 Attention", 1, "4")), true,
                List.of());

        assertThat(entries(result)).extracting(Node::startBasis).containsExactly(StartBasis.PAGE_START,
                StartBasis.PAGE_START);
        assertThat(entries(result)).extracting(Node::basis).containsOnly(PageBasis.LABEL);
    }

    @Test
    void aHeadingRunIntoItsTextIsFoundAsTheBeginningOfALine() {
        // "Test Automation" and the text after it on one line, as an extractor that glues them gives
        String text = "Test Automation Software testing is the activity of checking" + NL
                + "more text of the page" + NL + "Unit Tests Each unit test checks one function" + NL + "end";

        assertThat(SectionMapper.findHeading(text, "Test Automation", false)).hasValue(0);
        assertThat(SectionMapper.findHeading(text, "Unit Tests", false)).isPresent();
    }

    @Test
    void aShorterTitleIsNotTheHeadingOfALongerOne() {
        String text = "Memory systems and their design start here" + NL + "body text" + NL
                + "Memory is a thing that body text mentions" + NL + "end";

        // "Memory systems" is another entry of the page: the first line is not "Memory"
        assertThat(SectionMapper.findHeading(text, "Memory", false, 0, List.of("memorysystems"))).isEmpty();
        assertThat(SectionMapper.findHeading(text, "Memory systems", false, 0, List.of("memory"))).hasValue(0);
    }

    @Test
    void severalHeadingsGluedToTheirTextOnOnePageAreAllFound() {
        // the layout of a real book: three headings on a page, each followed by its first line on the same line
        String page = "Software testing Testing is the process of evaluating" + NL + "filler line one" + NL
                + "Unit tests Unit tests exercise a single function" + NL + "filler line two" + NL
                + "Integration tests Integration tests check the parts together" + NL + "filler line three";
        Map<Integer, String> texts = new HashMap<>();
        List<PageFacts> facts = new ArrayList<>();
        long offset = 0;
        for (int p = 1; p <= 4; p++) {
            String text = p == 2 ? page : "plain page " + p;
            texts.put(p, text);
            long end = offset + text.codePointCount(0, text.length());
            facts.add(new PageFacts(p, offset, end, null, SectionMapper.topOf(text)));
            offset = end + 1;
        }

        var result = SectionMapper.map(List.of(new Entry("Software testing", 1, null, 2),
                new Entry("Unit tests", 2, null, 2), new Entry("Integration tests", 2, null, 2)), facts, false,
                texts::get, List.of(), PageBasis.OUTLINE);

        List<Node> nodes = entries(result);
        assertThat(nodes).extracting(Node::startBasis).containsOnly(StartBasis.HEADING);
        assertThat(nodes).extracting(Node::charStart).isSorted().doesNotHaveDuplicates();
        assertThat(result.resolvedCount()).isEqualTo(3);
    }

    @Test
    void theLineAnOutlineDestinationPointsToStartsASectionWhoseTitleIsNotInTheText() {
        String text = "A line above" + NL + "Mem. systems and caches" + NL + "more text" + NL + "end";
        Map<Integer, String> texts = Map.of(1, "front", 2, text);
        List<PageFacts> facts = List.of(new PageFacts(1, 0, 5, null, SectionMapper.topOf("front")),
                new PageFacts(2, 6, 6 + text.length(), null, SectionMapper.topOf(text)));

        var result = SectionMapper.map(List.of(new Entry("Memory systems", 1, null, 2, "Mem. systems and caches")),
                facts, false, texts::get, List.of(), PageBasis.OUTLINE);

        Node node = entries(result).get(0);
        assertThat(node.startBasis()).isEqualTo(StartBasis.POSITION);
        assertThat(node.charStart()).isEqualTo(6 + "A line above".length() + 1);
    }

    @Test
    void romanAndArabicLabelsDoNotCollide() {
        // pages 1-4 are i-iv, page 5 on is 1, 2, ...; "1" is page 5, not page 1, and "iv" is page 4
        Book book = new Book(20, Map.of(4, "Preface", 5, "Chapter 1 Memory", 9, "Chapter 2 Attention"),
                p -> p <= 4 ? new String[] {"i", "ii", "iii", "iv"}[p - 1] : Integer.toString(p - 4));

        var result = book.map(List.of(e("Preface", 1, "iv"), e("Chapter 1 Memory", 1, "1"),
                e("Chapter 2 Attention", 1, "5")), true, List.of());

        assertThat(entries(result)).extracting(Node::pdfStart).containsExactly(4, 5, 9);
    }

    @Test
    void aRestartedNumberingPicksThePageThatShowsTheTitle() {
        // the label "1" is on pages 2 and 5; the chapter is on page 5
        Book book = new Book(10, Map.of(2, "Foreword", 5, "Chapter 1 Memory"),
                p -> p < 5 ? Integer.toString(p - 1) : Integer.toString(p - 4));

        var result = book.map(List.of(e("Chapter 1 Memory", 1, "1")), true, List.of());

        assertThat(entries(result).get(0).pdfStart()).isEqualTo(5);
    }

    @Test
    void nestedLevelsMakeATreeAndAParentIncludesItsChildren() {
        Book book = new Book(20, Map.of(2, "Part One", 3, "Chapter 1", 6, "Chapter 2", 12, "Part Two"),
                p -> Integer.toString(p));

        var result = book.map(List.of(e("Part One", 1, "2"), e("Chapter 1", 2, "3"), e("Chapter 2", 2, "6"),
                e("Part Two", 1, "12")), true, List.of());

        List<Node> nodes = entries(result);
        assertThat(nodes).extracting(Node::depth).containsExactly(1, 2, 2, 1);
        assertThat(nodes.get(1).parent()).isEqualTo(nodes.get(0).index());
        assertThat(nodes.get(2).parent()).isEqualTo(nodes.get(0).index());
        assertThat(nodes.get(3).parent()).isEqualTo(-1);
        assertThat(nodes.get(0).pdfStart()).isEqualTo(2);
        assertThat(nodes.get(0).charEnd()).isEqualTo(nodes.get(3).charStart());
        assertThat(nodes.get(2).charEnd()).isEqualTo(nodes.get(3).charStart());
    }

    @Test
    void anEntryWhoseNumberGoesBackwardsIsAGapNotAGuess() {
        Book book = new Book(30, Map.of(), p -> Integer.toString(p));

        var result = book.map(List.of(e("A", 1, "3"), e("B", 1, "25"), e("C", 1, "9"), e("D", 1, "12"),
                e("E", 1, "400")), true, List.of());

        List<Node> nodes = entries(result);
        // B (25) breaks the order of 3, 9, 12; E does not exist
        assertThat(nodes).extracting(Node::pdfStart).containsExactly(3, null, 9, 12, null);
        assertThat(nodes.get(1).basis()).isEqualTo(PageBasis.UNRESOLVED);
        assertThat(nodes.get(1).charStart()).isNull();
        // the unresolved ones do not cut the ranges of the others
        assertThat(nodes.get(0).charEnd()).isEqualTo(nodes.get(2).charStart());
    }

    @Test
    void anEntryWithoutAPageIsFoundByItsTitleBetweenItsNeighbours() {
        Book book = new Book(30, Map.of(4, "Chapter One", 9, "Interlude about time", 15, "Chapter Two"),
                p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter One", 1, "4"), e("Interlude about time", 1, null),
                e("Chapter Two", 1, "15")), true, List.of());

        assertThat(entries(result).get(1).pdfStart()).isEqualTo(9);
        assertThat(entries(result).get(1).basis()).isEqualTo(PageBasis.HEADING);
    }

    @Test
    void theHeadingInsideAPageMovesTheStartAndTheNeighbourPageIsTried() {
        Book book = new Book(10, Map.of(5, "Chapter 7 Memory"), p -> Integer.toString(p));

        // the contents say page 4 but the heading is on page 5
        var result = book.map(List.of(e("Chapter 7 Memory", 1, "4")), true, List.of());

        assertThat(entries(result).get(0).pdfStart()).isEqualTo(5);
    }

    @Test
    void theNeighbourPageShiftNeverGoesPastTheNextEntry() {
        // entry A says page 4 but its heading is on page 5, where entry B (page 5) also starts after it: A moves to 5,
        // and B stays behind A on the page; the starts do not run backwards
        Map<Integer, String> headings = Map.of(5, "Chapter A Alpha\nwords\nChapter B Beta");
        Book book = new Book(10, headings, p -> Integer.toString(p));

        var result = book.map(List.of(e("Chapter A Alpha", 1, "4"), e("Chapter B Beta", 1, "5")), true, List.of());

        List<Node> nodes = entries(result);
        assertThat(nodes.get(0).charStart()).isLessThan(nodes.get(1).charStart());
        assertThat(nodes.get(0).charEnd()).isEqualTo(nodes.get(1).charStart());
    }

    @Test
    void aSectionWithoutAPageKeepsItsResolvedChildrenInsideTheirResolvedParent() {
        Book book = new Book(30, Map.of(3, "Chapter 1 Memory", 5, "1.2 Recall", 8, "1.2.1 Cues"), p -> Integer.toString(p));

        // 1.1 cannot be placed; 1.2 is a resolved child of an unresolved level in between
        var result = book.map(List.of(e("Chapter 1 Memory", 1, "3"), e("1.1 Unplaced", 2, "999"),
                e("1.1.1 Deep", 3, "998"), e("1.2 Recall", 2, "5"), e("1.2.1 Cues", 3, "8")), true, List.of());

        List<Node> nodes = entries(result);
        assertThat(nodes).extracting(Node::pdfStart).containsExactly(3, null, null, 5, 8);
        assertThat(nodes.get(0).charEnd()).isEqualTo(result.nodes().get(result.nodes().size() - 1).charEnd());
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

    @Test
    void findHeadingWantsTheWholeLineNotALongerTitleThatStartsWithIt() {
        assertThat(SectionMapper.findHeading("Memory systems\nbody", "Memory", true)).isEmpty();
        assertThat(SectionMapper.findHeading("Memory\nbody", "Memory", true)).hasValue(0);
        // a running page number after the title is not part of it
        assertThat(SectionMapper.findHeading("Memory 45\nbody", "Memory", true)).hasValue(0);
        assertThat(SectionMapper.findHeading("Memory iv\nbody", "Memory", true)).hasValue(0);
    }

    // ---- Layouts of real books (Packt-style chapter openers, outlines whose destinations carry no position) ----

    @Test
    void aChapterNumberOnItsOwnLineAboveAHeadingWrappedOverBlankLinesIsTheHeadingOfThatChapter() {
        String text = "8\n\nTest Automation\n\nfor Performance\nPerformance testing ensures the speed";

        // "Chapter 8: Test Automation \nfor Performance" in the outline
        assertThat(SectionMapper.findHeading(text, "Chapter 8: Test Automation \nfor Performance", false)).hasValue(0);
        assertThat(SectionMapper.findHeading("running header\n" + text, "Chapter 8: Test Automation for Performance",
                false)).hasValue("running header\n".length());
    }

    @Test
    void aChapterNumberLineThatIsAnotherNumberIsNotPartOfTheHeading() {
        String text = "7\nTest Automation for Performance\nbody";

        assertThat(SectionMapper.findHeading(text, "Chapter 8: Test Automation for Performance", false)).hasValue(2);
    }

    @Test
    void aNumberedOutlineTitleIsFoundAsTheTitleBelowItsChapterLabel() {
        String text = "CHAPTER 1\nIntroduction\n\nBoth in life and programming, it is not just what we say";

        assertThat(SectionMapper.findHeading(text, "1. Introduction", false)).hasValue(0);
        assertThat(SectionMapper.findHeading("x\n2\nExploit Fluency\nbody", "2. Exploit Fluency", false)).hasValue(2);
        // a section number names no chapter line above it
        assertThat(SectionMapper.findHeading("7\nUse invoke\nbody", "2.3 Use invoke", false)).hasValue(2);
    }

    @Test
    void aTitleWithItsNumberTakenOffMustStillBeLongEnoughToLookFor() {
        assertThat(SectionMapper.findHeading("Me\nbody", "1. Me", false)).isEmpty();
    }

    @Test
    void aHeadingWrappedOverSixLinesIsFoundButNotOneThatNeverEnds() {
        String wrapped = "Integrating\nan\nInteractive\nQuestion\nand Answering\nApp\nbody text";

        assertThat(SectionMapper.findHeading(wrapped, "Integrating an Interactive Question and Answering App", false))
                .hasValue(0);
        assertThat(SectionMapper.findHeading("Integrating\nan\nInteractive\nbody\nmore body",
                "Integrating an Interactive Question and Answering App", false)).isEmpty();
    }

    @Test
    void anOutlineThatListsAnEntryOutOfPageOrderPlacesIt() {
        // "Copyright" is bookmarked after "Preface" but is on page 3, before "Contributors" on page 4
        Book book = new Book(30, Map.of(2, "Title Page", 4, "Contributors", 12, "Preface"), p -> null);

        var result = book.map(List.of(new Entry("Title Page", 1, null, 2), new Entry("Contributors", 1, null, 4),
                new Entry("Preface", 1, null, 12), new Entry("Copyright", 1, null, 3),
                new Entry("Part 1", 1, null, 18), new Entry("Chapter 1", 2, null, 20)), false, List.of());

        List<Node> nodes = entries(result);
        assertThat(nodes).extracting(n -> n.entry().title()).containsExactly("Title Page", "Copyright",
                "Contributors", "Preface", "Part 1", "Chapter 1");
        assertThat(nodes).extracting(Node::pdfStart).containsExactly(2, 3, 4, 12, 18, 20);
    }

    @Test
    void orderingByPageMovesTheSubtreeAndKeepsEntriesWithoutAPage() {
        var entries = List.of(new Entry("B", 1, null, 10), new Entry("B.1", 2, null, 11),
                new Entry("B.2", 2, null, null), new Entry("A", 1, null, 4), new Entry("A.1", 2, null, 5),
                new Entry("C", 1, null, 20));

        assertThat(SectionMapper.orderByPage(entries)).extracting(Entry::title).containsExactly("A", "A.1", "B",
                "B.1", "B.2", "C");
        var inOrder = List.of(new Entry("A", 1, null, 4), new Entry("B", 1, null, 10), new Entry("C", 1, null, null));
        assertThat(SectionMapper.orderByPage(inOrder)).isSameAs(inOrder);
    }
}
