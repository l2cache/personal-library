package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.processing.SectionTree.StartBasis;

import org.junit.jupiter.api.Test;

class SectionBoundedChunkerTest {

    private static final IndexingProperties CONFIG = new IndexingProperties(100, 140, 20, 0.15, 64, 40000);

    /** Sentences of varying length, paragraphs every few sentences. */
    private static String prose(Random random, int sentences) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < sentences; i++) {
            int words = 4 + random.nextInt(25);
            for (int w = 0; w < words; w++) {
                text.append(w == 0 ? "Word" : "word").append(random.nextInt(1000)).append(w == words - 1 ? "." : " ");
            }
            text.append(i % 5 == 4 ? "\n\n" : " ");
        }
        return text.toString();
    }

    private static Section section(UUID id, UUID parent, int ordinal, int level, Kind kind, String title, Long start,
            Long end) {
        return new Section(id, parent, ordinal, level, kind, KindBasis.DEFAULT, title, null, 1, 1, start, end,
                PageBasis.OUTLINE, StartBasis.HEADING);
    }

    private static PageSpans pagesOf(long length) {
        List<PageSpans.Page> pages = new ArrayList<>();
        long page = 3000;
        for (long start = 0, n = 1; start < length; start += page, n++) {
            pages.add(new PageSpans.Page((int) n, start, Math.min(length, start + page), "p" + n));
        }
        return new PageSpans(pages);
    }

    private record Book(String text, SectionTree tree, List<Section> sections) {
    }

    /** Front matter, a contents section, a chapter with two sections (the second one empty) and an index. */
    private static Book book(long seed) {
        Random random = new Random(seed);
        String front = prose(random, 6);
        String contents = prose(random, 5);
        String chapterHead = prose(random, 30);
        String sub = prose(random, 60);
        String empty = "";
        String index = prose(random, 8);
        String text = front + contents + chapterHead + sub + empty + index;
        long a = front.codePointCount(0, front.length());
        long b = a + contents.codePointCount(0, contents.length());
        long c = b + chapterHead.codePointCount(0, chapterHead.length());
        long d = c + sub.codePointCount(0, sub.length());
        long total = text.codePointCount(0, text.length());
        UUID chapter = UUID.randomUUID();
        List<Section> sections = List.of(
                section(UUID.randomUUID(), null, 0, 1, Kind.FRONT_MATTER, "Front", 0L, a),
                section(UUID.randomUUID(), null, 1, 1, Kind.CONTENTS, "Contents", a, b),
                section(chapter, null, 2, 1, Kind.CHAPTER, "One", b, d),
                section(UUID.randomUUID(), chapter, 3, 2, Kind.SECTION, "One A", c, d),
                section(UUID.randomUUID(), chapter, 4, 2, Kind.SECTION, "One B", d, d),
                section(UUID.randomUUID(), null, 5, 1, Kind.INDEX, "Index", d, total));
        return new Book(text, new SectionTree(SectionTree.Source.OUTLINE, 1, "test", sections), sections);
    }

    private static SectionBoundedChunker.Plan plan(Book book) {
        int[] cps = book.text().codePoints().toArray();
        return SectionBoundedChunker.plan(book.tree(),
                (s, e) -> new String(cps, (int) s, (int) (e - s)), pagesOf(cps.length), CONFIG);
    }

    @Test
    void everyCharacterOfAnIndexedOwnRangeIsInExactlyOneChunkCore() {
        for (long seed = 1; seed <= 20; seed++) {
            Book book = book(seed);
            SectionBoundedChunker.Plan plan = plan(book);
            for (Section section : book.sections()) {
                if (section.kind() == Kind.CONTENTS || section.kind() == Kind.INDEX) {
                    continue;
                }
                for (SectionTree.CharRange range : book.tree().ownRanges(section)) {
                    List<PlannedChunk> mine = plan.chunks().stream()
                            .filter(c -> c.sectionId().equals(section.id()) && c.coreStart() >= range.start()
                                    && c.charEnd() <= range.end())
                            .sorted(Comparator.comparingLong(PlannedChunk::coreStart)).toList();
                    // cores tile the range apart from leading and trailing white space
                    long position = range.start();
                    for (PlannedChunk chunk : mine) {
                        String gap = book.text().codePoints().skip(position).limit(chunk.coreStart() - position)
                                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                                .toString();
                        assertThat(gap.isBlank()).as("seed %d gap before %d", seed, chunk.coreStart()).isTrue();
                        position = chunk.charEnd();
                    }
                    String rest = book.text().codePoints().skip(position).limit(range.end() - position)
                            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                            .toString();
                    assertThat(rest.isBlank()).as("seed %d tail", seed).isTrue();
                }
            }
        }
    }

    @Test
    void aChunkNeverCrossesASectionBoundaryAndOverlapStaysInsideTheSameText() {
        Book book = book(3);
        SectionBoundedChunker.Plan plan = plan(book);
        for (PlannedChunk chunk : plan.chunks()) {
            Section section = book.sections().stream().filter(s -> s.id().equals(chunk.sectionId())).findFirst()
                    .orElseThrow();
            boolean inside = book.tree().ownRanges(section).stream()
                    .anyMatch(r -> chunk.charStart() >= r.start() && chunk.charEnd() <= r.end());
            assertThat(inside).as("chunk %d..%d of %s", chunk.charStart(), chunk.charEnd(), section.title()).isTrue();
            assertThat(chunk.charStart()).isLessThanOrEqualTo(chunk.coreStart());
            assertThat(chunk.coreStart()).isLessThan(chunk.charEnd());
        }
    }

    @Test
    void sizesRespectTheBudgetAndTheOverlapIsExplicit() {
        SectionBoundedChunker.Plan plan = plan(book(5));
        assertThat(plan.chunks()).isNotEmpty();
        assertThat(plan.chunks()).allSatisfy(c -> assertThat(c.tokens()).isLessThanOrEqualTo(CONFIG.chunkMaxTokens()));
        assertThat(plan.chunks()).anySatisfy(c -> assertThat(c.coreStart()).isGreaterThan(c.charStart()));
        assertThat(plan.chunks()).extracting(PlannedChunk::ordinal).containsExactlyElementsOf(
                java.util.stream.IntStream.range(0, plan.chunks().size()).boxed().toList());
    }

    @Test
    void contentsAndIndexAreNotIndexedAndEmptySectionsStayOut() {
        Book book = book(7);
        SectionBoundedChunker.Plan plan = plan(book);
        assertThat(plan.chunks()).extracting(PlannedChunk::sectionKind).doesNotContain(Kind.CONTENTS, Kind.INDEX);
        assertThat(plan.chunks()).extracting(PlannedChunk::sectionTitle).doesNotContain("One B");
        assertThat(plan.skipped()).containsKeys("not indexed: contents", "not indexed: index", "no text of its own");
    }

    @Test
    void theParentsOwnTextIsNotCutAcrossItsChild() {
        Book book = book(9);
        SectionBoundedChunker.Plan plan = plan(book);
        long childStart = book.sections().get(3).charStart();
        assertThat(plan.chunks()).filteredOn(c -> c.sectionTitle().equals("One"))
                .allSatisfy(c -> assertThat(c.charEnd()).isLessThanOrEqualTo(childStart));
        assertThat(plan.chunks()).filteredOn(c -> c.sectionTitle().equals("One A"))
                .allSatisfy(c -> assertThat(c.headingPath()).isEqualTo("One › One A"));
    }

    @Test
    void theSameBookIsChunkedTheSameWayAgain() {
        Book book = book(11);
        assertThat(plan(book).chunks()).isEqualTo(plan(book).chunks());
    }

    @Test
    void chunksCarryPagesAndPrintedLabels() {
        SectionBoundedChunker.Plan plan = plan(book(13));
        assertThat(plan.chunks()).allSatisfy(c -> {
            assertThat(c.pageStart()).isLessThanOrEqualTo(c.pageEnd());
            assertThat(c.labelStart()).isEqualTo("p" + c.pageStart());
        });
    }
}
