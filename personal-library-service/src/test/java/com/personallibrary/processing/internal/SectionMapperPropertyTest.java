package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.CharRange;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.processing.SectionTree.StartBasis;
import com.personallibrary.processing.internal.SectionMapper.Entry;
import com.personallibrary.processing.internal.SectionMapper.Node;
import com.personallibrary.processing.internal.SectionMapper.PageFacts;
import com.personallibrary.processing.internal.SectionMapper.Run;

import org.junit.jupiter.api.Test;

/**
 * Random trees against the invariants of a section tree: the resolved starts do not decrease in document order, a
 * section lies inside its nearest resolved ancestor, the own ranges are pairwise disjoint, and together they are
 * exactly the text of the book. The trees have unresolved sections at every level, several sections on one page,
 * roman and arabic labels that collide, a restarted numbering, contents pages and back headings.
 */
class SectionMapperPropertyTest {

    private static final String[] ROMAN = {"i", "ii", "iii", "iv", "v", "vi", "vii", "viii"};

    private record Case(List<PageFacts> facts, Map<Integer, String> texts, List<Entry> entries, boolean labelsUsable,
            List<Run> contents) {
    }

    private static Case generate(long seed) {
        Random random = new Random(seed);
        int pageCount = 8 + random.nextInt(60);
        Map<Integer, String> texts = new HashMap<>();
        List<PageFacts> facts = new ArrayList<>();
        int frontPages = random.nextInt(Math.min(6, pageCount / 2));
        boolean labelled = random.nextInt(4) > 0;
        List<String> headingPool = new ArrayList<>();
        long offset = 0;
        for (int p = 1; p <= pageCount; p++) {
            StringBuilder text = new StringBuilder();
            int headings = random.nextInt(5) == 0 ? 2 + random.nextInt(2) : random.nextInt(3) == 0 ? 1 : 0;
            for (int h = 0; h < headings; h++) {
                String title = "Heading " + p + " " + h;
                headingPool.add(title);
                text.append(title).append('\n').append("some body text of the section\n");
            }
            if (random.nextInt(15) == 0) {
                text.append(random.nextBoolean() ? "Index" : "Bibliography").append('\n');
            }
            text.append("x".repeat(20 + random.nextInt(60)));
            String page = text.toString();
            texts.put(p, page);
            long end = offset + page.codePointCount(0, page.length());
            String label = !labelled ? null
                    : p <= frontPages ? ROMAN[Math.min(p - 1, ROMAN.length - 1)]
                    : random.nextInt(12) == 0 ? null : Integer.toString(p - frontPages);
            facts.add(new PageFacts(p, offset, end, label, SectionMapper.topOf(page)));
            offset = end + 1;
        }
        int entryCount = 3 + random.nextInt(40);
        List<Entry> entries = new ArrayList<>();
        int level = 1;
        for (int i = 0; i < entryCount; i++) {
            int move = random.nextInt(4);
            level = move == 0 ? Math.max(1, level - 1 - random.nextInt(2)) : move == 1 ? Math.min(4, level + 1) : level;
            int page = 1 + random.nextInt(pageCount);
            String title = random.nextInt(3) == 0 || headingPool.isEmpty() ? "Missing entry " + i
                    : headingPool.get(random.nextInt(headingPool.size()));
            String printed = switch (random.nextInt(6)) {
                case 0 -> null;
                case 1 -> ROMAN[random.nextInt(ROMAN.length)];
                case 2 -> Integer.toString(page - frontPages + random.nextInt(3) - 1);
                case 3 -> "999";
                default -> Integer.toString(Math.max(1, page - frontPages));
            };
            entries.add(new Entry(title, level, printed, null));
        }
        // a few entries in reading order, so that most of the list places
        entries.sort(Comparator.comparingInt(e -> e.printedLabel() != null && e.printedLabel().matches("\\d+")
                ? Integer.parseInt(e.printedLabel()) : 0));
        List<Run> contents = random.nextInt(3) == 0 ? List.of(new Run(1 + random.nextInt(pageCount / 2),
                pageCount / 2 + random.nextInt(pageCount / 2))) : List.of();
        contents = contents.stream().filter(r -> r.from() <= r.to()).toList();
        return new Case(facts, texts, entries, labelled && random.nextInt(4) > 0, contents);
    }

    private static SectionTree tree(SectionMapper.Result result) {
        List<UUID> ids = new ArrayList<>();
        result.nodes().forEach(n -> ids.add(UUID.randomUUID()));
        List<Section> sections = new ArrayList<>();
        for (Node n : result.nodes()) {
            sections.add(new Section(ids.get(n.index()), n.parent() < 0 ? null : ids.get(n.parent()), n.index(),
                    n.depth(), n.kind() == null ? Kind.CHAPTER : n.kind(), KindBasis.DEFAULT, n.entry().title(), null,
                    n.pdfStart(), n.pdfEnd(), n.charStart(), n.charEnd(), n.basis(), n.startBasis()));
        }
        return new SectionTree(SectionTree.Source.TOC, 1, "test", sections);
    }

    /** The invariants of a tree; returns {resolved, unresolved} counts. */
    private static int[] check(String where, SectionMapper.Result result, long bookEnd) {
        int resolvedTotal = 0;
        int unresolvedTotal = 0;
        SectionTree tree = tree(result);

        // starts do not decrease in pre-order; only a section that shares its page has no text
        long previous = -1;
        for (Section s : tree.sections()) {
            if (s.resolved()) {
                assertThat(s.charStart()).as(where + " start of " + s.title()).isGreaterThanOrEqualTo(previous);
                if (s.startBasis() != StartBasis.SHARED) {
                    assertThat(s.charEnd()).as(where + " no empty section " + s.title()).isGreaterThan(s.charStart());
                }
                assertThat(s.startBasis()).as(where + " " + s.title()).isNotEqualTo(StartBasis.NONE);
                previous = s.charStart();
                resolvedTotal++;
            } else {
                assertThat(s.startBasis()).isEqualTo(StartBasis.NONE);
                unresolvedTotal++;
            }
        }
        // a section lies inside its nearest resolved ancestor
        for (Section s : tree.sections()) {
            if (!s.resolved()) {
                continue;
            }
            for (Section child : tree.rangeChildren(s)) {
                assertThat(child.charStart()).as(where + " " + child.title() + " in " + s.title())
                        .isGreaterThanOrEqualTo(s.charStart());
                assertThat(child.charEnd()).as(where + " " + child.title() + " in " + s.title())
                        .isLessThanOrEqualTo(s.charEnd());
            }
        }
        // own ranges are disjoint and are exactly the text
        List<CharRange> own = new ArrayList<>();
        for (Section s : tree.sections()) {
            own.addAll(tree.ownRanges(s));
        }
        own.sort(Comparator.comparingLong(CharRange::start));
        long position = 0;
        for (CharRange range : own) {
            assertThat(range.start()).as(where + " gap or overlap before " + range).isEqualTo(position);
            assertThat(range.end()).isGreaterThan(range.start());
            position = range.end();
        }
        if (tree.sections().stream().anyMatch(Section::resolved)) {
            assertThat(position).as(where + " the text is covered to its end").isEqualTo(bookEnd);
        }
        return new int[] {resolvedTotal, unresolvedTotal};
    }

    @Test
    void randomTreesKeepTheInvariants() {
        int resolvedTotal = 0;
        int unresolvedTotal = 0;
        for (long seed = 0; seed < 4000; seed++) {
            Case c = generate(seed);
            var result = SectionMapper.map(c.entries(), c.facts(), c.labelsUsable(), c.texts()::get, c.contents(),
                    PageBasis.OUTLINE);
            int[] counts = check("seed " + seed, result, c.facts().get(c.facts().size() - 1).charEnd());
            resolvedTotal += counts[0];
            unresolvedTotal += counts[1];
        }
        // the generator really produces both placed and unplaced sections
        assertThat(resolvedTotal).isGreaterThan(10_000);
        assertThat(unresolvedTotal).isGreaterThan(5_000);
    }

    /**
     * An outline names the page of every entry, but the page texts show only some of the titles (the others are glued
     * into running text or absent): every entry is placed anyway, several entries share pages, and the invariants hold.
     */
    @Test
    void everyOutlineEntryWithAPageIsPlacedEvenWhenItsHeadingIsNotFound() {
        int shared = 0;
        for (long seed = 0; seed < 3000; seed++) {
            Random random = new Random(seed);
            int pageCount = 5 + random.nextInt(40);
            Map<Integer, String> texts = new HashMap<>();
            List<PageFacts> facts = new ArrayList<>();
            long offset = 0;
            List<Entry> entries = new ArrayList<>();
            int level = 1;
            for (int p = 1; p <= pageCount; p++) {
                StringBuilder text = new StringBuilder();
                int headings = random.nextInt(4) == 0 ? 0 : 1 + random.nextInt(4);
                for (int h = 0; h < headings; h++) {
                    String title = "Topic " + p + "." + h + " " + "xyz".repeat(h + 1);
                    level = Math.max(1, Math.min(4, level + random.nextInt(3) - 1));
                    entries.add(new Entry(title, level, null, p));
                    switch (random.nextInt(3)) {
                        case 0 -> text.append(title).append('\n');
                        case 1 -> text.append("Body words ").append(title.toLowerCase()).append(" glued\n");
                        default -> text.append("Unrelated text line\n");
                    }
                    text.append("running text of the section ").append("w".repeat(random.nextInt(50))).append('\n');
                }
                text.append("x".repeat(10 + random.nextInt(40)));
                String page = text.toString();
                texts.put(p, page);
                long end = offset + page.codePointCount(0, page.length());
                facts.add(new PageFacts(p, offset, end, null, SectionMapper.topOf(page)));
                offset = end + 1;
            }
            var result = SectionMapper.map(entries, facts, false, texts::get, List.of(), PageBasis.OUTLINE);
            assertThat(result.resolvedCount()).as("seed " + seed + " every entry has its page")
                    .isEqualTo(result.entryCount());
            shared += (int) result.nodes().stream().filter(n -> n.startBasis() == StartBasis.SHARED).count();
            check("seed " + seed, result, facts.get(facts.size() - 1).charEnd());
        }
        assertThat(shared).as("the generator produces sections that share a page").isGreaterThan(500);
    }

    /**
     * Chapter openers as the real books lay them out - the number on a line of its own, a title wrapped over several
     * lines with blank lines between, a "CHAPTER n" label - against outline titles with the numbering written in
     * ("Chapter n: Title", "n. Title", "Title"), outline destinations that name only a page, and bookmarks listed out of
     * page order. Every opener is found at its first line and the invariants of a tree hold.
     */
    @Test
    void chapterOpenersAreFoundWhateverTheirLayout() {
        String[] words = {"Forecasting", "Anomalies", "Natural", "Language", "Explore", "Data", "Cognitive", "Services",
                "Integrating", "Question", "Answering", "Power", "Vision", "Responsible", "Training", "Model"};
        for (long seed = 0; seed < 1500; seed++) {
            Random random = new Random(seed);
            int chapters = 3 + random.nextInt(12);
            int pageCount = chapters * 3 + 4;
            Map<Integer, String> texts = new HashMap<>();
            Map<Integer, Integer> openerPage = new HashMap<>();
            Map<Integer, Integer> expectedOffset = new HashMap<>();
            List<Entry> entries = new ArrayList<>();
            List<Entry> inOrder = new ArrayList<>();
            for (int p = 1; p <= pageCount; p++) {
                texts.put(p, "body of page " + p + " " + "x".repeat(40));
            }
            for (int c = 1; c <= chapters; c++) {
                int page = 2 + (c - 1) * 3;
                List<String> title = new ArrayList<>();
                int wordCount = 1 + random.nextInt(6);
                for (int w = 0; w < wordCount; w++) {
                    title.add(words[random.nextInt(words.length)] + (w == 0 ? c : ""));
                }
                String flat = String.join(" ", title);
                StringBuilder opener = new StringBuilder();
                int layout = random.nextInt(3);
                if (layout == 0) {
                    opener.append(c).append("\n\n");
                } else if (layout == 1) {
                    opener.append("CHAPTER ").append(c).append('\n');
                }
                int perLine = 1 + random.nextInt(2);
                for (int w = 0; w < title.size(); w += perLine) {
                    opener.append(String.join(" ", title.subList(w, Math.min(title.size(), w + perLine))))
                            .append(random.nextBoolean() ? "\n\n" : "\n");
                }
                texts.put(page, opener + "first line of the chapter " + "x".repeat(30));
                openerPage.put(c, page);
                String listed = switch (random.nextInt(3)) {
                    case 0 -> "Chapter " + c + ": " + flat;
                    case 1 -> c + ". " + flat;
                    default -> flat;
                };
                // a bare chapter number line belongs to the heading only when the outline names the number
                int numberLine = Integer.toString(c).length() + 2;
                expectedOffset.put(c, layout == 0 && listed.equals(flat) ? numberLine : 0);
                Entry entry = new Entry(listed, 1, null, page);
                entries.add(entry);
                inOrder.add(entry);
            }
            if (random.nextInt(3) == 0 && entries.size() > 3) {
                Entry moved = entries.remove(1 + random.nextInt(entries.size() - 2)); // not the first: a page below all the others is distrusted
                entries.add(moved);
            }
            List<PageFacts> facts = new ArrayList<>();
            long offset = 0;
            for (int p = 1; p <= pageCount; p++) {
                String page = texts.get(p);
                long end = offset + page.codePointCount(0, page.length());
                facts.add(new PageFacts(p, offset, end, null, SectionMapper.topOf(page)));
                offset = end + 1;
            }
            var result = SectionMapper.map(entries, facts, false, texts::get, List.of(), PageBasis.OUTLINE);
            check("seed " + seed, result, facts.get(pageCount - 1).charEnd());
            var listed = result.nodes().stream().filter(n -> n.kind() == null).toList();
            assertThat(listed).as("seed " + seed).extracting(n -> n.entry().title())
                    .containsExactlyElementsOf(inOrder.stream().map(Entry::title).toList());
            for (int c = 1; c <= chapters; c++) {
                Node node = listed.get(c - 1);
                String where = "seed " + seed + " chapter " + c + " " + node.entry().title();
                assertThat(node.startBasis()).as(where).isEqualTo(StartBasis.HEADING);
                assertThat(node.charStart()).as(where).isEqualTo(facts.get(openerPage.get(c) - 1).charStart() + expectedOffset.get(c));
            }
        }
    }
}
