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
                    n.pdfStart(), n.pdfEnd(), n.charStart(), n.charEnd(), n.basis()));
        }
        return new SectionTree(SectionTree.Source.TOC, 1, "test", sections);
    }

    @Test
    void randomTreesKeepTheInvariants() {
        int resolvedTotal = 0;
        int unresolvedTotal = 0;
        for (long seed = 0; seed < 4000; seed++) {
            Case c = generate(seed);
            var result = SectionMapper.map(c.entries(), c.facts(), c.labelsUsable(), c.texts()::get, c.contents(),
                    PageBasis.OUTLINE);
            long bookEnd = c.facts().get(c.facts().size() - 1).charEnd();
            SectionTree tree = tree(result);
            String where = "seed " + seed;

            // starts do not decrease in pre-order
            long previous = -1;
            for (Section s : tree.sections()) {
                if (s.resolved()) {
                    assertThat(s.charStart()).as(where + " start of " + s.title()).isGreaterThanOrEqualTo(previous);
                    assertThat(s.charEnd()).as(where + " no empty section " + s.title()).isGreaterThan(s.charStart());
                    previous = s.charStart();
                    resolvedTotal++;
                } else {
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
        }
        // the generator really produces both placed and unplaced sections
        assertThat(resolvedTotal).isGreaterThan(10_000);
        assertThat(unresolvedTotal).isGreaterThan(5_000);
    }
}
