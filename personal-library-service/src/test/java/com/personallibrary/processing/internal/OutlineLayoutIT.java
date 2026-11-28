package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.processing.SectionTree.StartBasis;

import org.junit.jupiter.api.Test;

/**
 * Books laid out like the real ones that lost sections: several headings in a larger font on a page, each directly
 * followed by body text, an outline whose destinations name a page and a position. Every outline entry must be placed.
 */
class OutlineLayoutIT extends AbstractSectionIT {

    private static final int PAGES = 24;

    record Layout(byte[] pdf, int entries) {
    }

    /** Pages with three headings each (the second page has "Memory" and "Memory systems"), body text below each. */
    static Layout book(String marker, int pageCount, boolean positioned, boolean alternateTitles) {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= pageCount; p++) {
            List<TocBooks.Line> lines = new ArrayList<>();
            for (int h = 0; h < 3; h++) {
                String title = p == 2 && h == 0 ? "Memory" : p == 2 && h == 1 ? "Memory systems"
                        : "Topic " + p + "." + h + " of the book";
                String line = alternateTitles ? (h + 1) + ". " + title : title;
                lines.add(TocBooks.Line.spaced(line, 16, h == 0 ? 0 : 24));
                for (int b = 0; b < 3; b++) {
                    lines.add(TocBooks.Line.body("Body line " + b + " under " + title + " on page " + p));
                }
                outline.add(positioned || alternateTitles
                        ? new TocBooks.Bookmark(title, h == 0 ? 1 : 2, p, line)
                        : new TocBooks.Bookmark(title, h == 0 ? 1 : 2, p));
            }
            pages.add(lines);
        }
        return new Layout(TocBooks.build(marker, pages, outline, List.of()), outline.size());
    }

    private void assertEveryEntryPlaced(UUID id, int entries) {
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.OUTLINE);
        List<Section> listed = tree.sections().stream().filter(s -> s.pageBasis() == PageBasis.OUTLINE).toList();
        assertThat(listed).hasSize(entries);
        assertThat(tree.sections()).noneMatch(s -> s.pageBasis() == PageBasis.UNRESOLVED);
        assertThat(tree.sections()).allSatisfy(s -> assertThat(s.resolved()).isTrue());
        assertCoversTheText(id, tree);
        // sections that share a page are told apart: distinct, ordered, non-empty
        assertThat(listed).allSatisfy(s -> assertThat(s.charEnd()).isGreaterThan(s.charStart()));
        assertThat(listed).extracting(Section::charStart).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void headingsFollowedByBodyTextAreFoundByTheirTitles() throws Exception {
        Layout layout = book("layout-" + System.nanoTime(), PAGES, false, false);
        UUID id = upload(layout.pdf());
        engine.runUntilIdle();

        assertEveryEntryPlaced(id, layout.entries());
        SectionTree tree = tree(id);
        assertThat(tree.sections()).filteredOn(s -> s.pageBasis() == PageBasis.OUTLINE)
                .allSatisfy(s -> assertThat(s.startBasis()).isEqualTo(StartBasis.HEADING));
        // "Memory" is the line "Memory", not the line "Memory systems", on the same page
        assertThat(section(tree, "Memory systems").charStart()).isGreaterThan(section(tree, "Memory").charStart());
        assertThat(section(tree, "Memory systems").parentId()).isEqualTo(section(tree, "Memory").id());
    }

    @Test
    void positionsInTheOutlineFindHeadingsWhoseTitlesAreNotTheText() throws Exception {
        Layout layout = book("positioned-" + System.nanoTime(), PAGES, true, true);
        UUID id = upload(layout.pdf());
        engine.runUntilIdle();

        assertEveryEntryPlaced(id, layout.entries());
        assertThat(tree(id).sections()).filteredOn(s -> s.pageBasis() == PageBasis.OUTLINE)
                .allSatisfy(s -> assertThat(s.startBasis()).isEqualTo(StartBasis.POSITION));
    }

    @Test
    void entriesThatCannotBeToldApartKeepTheirPageAndShareIt() throws Exception {
        // the outline titles say nothing the text shows, and there are no positions
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= 14; p++) {
            pages.add(TocBooks.prose(p));
            outline.add(new TocBooks.Bookmark("Alpha " + p, 1, p));
            outline.add(new TocBooks.Bookmark("Beta " + p, 1, p));
        }
        UUID id = upload(TocBooks.build("shared-" + System.nanoTime(), pages, outline, List.of()));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(tree.sections()).noneMatch(s -> s.pageBasis() == PageBasis.UNRESOLVED);
        assertThat(section(tree, "Alpha 3").startBasis()).isEqualTo(StartBasis.PAGE_START);
        Section beta = section(tree, "Beta 3");
        assertThat(beta.startBasis()).isEqualTo(StartBasis.SHARED);
        assertThat(beta.pdfPageStart()).isEqualTo(3);
        assertThat(beta.charEnd()).isEqualTo(beta.charStart());
        assertCoversTheText(id, tree);
    }

    /**
     * Chapter openers of a publisher's layout: the chapter number in a large font on a line of its own, the title
     * wrapped over lines below it, the outline titled "Chapter n: Title" with destinations that name only a page, and
     * one bookmark listed out of page order.
     */
    @Test
    void chapterOpenersWithTheNumberOnItsOwnLineAreFoundAtTheirNumber() throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        pages.add(TocBooks.prose(1));
        pages.add(List.of(TocBooks.Line.body("Copyright and credits"), TocBooks.Line.body("All rights reserved")));
        int[] chapterPages = new int[4];
        for (int c = 1; c <= 4; c++) {
            for (int i = 0; i < 3; i++) {
                pages.add(TocBooks.prose(pages.size() + 1));
            }
            chapterPages[c - 1] = pages.size() + 1;
            List<TocBooks.Line> opener = new ArrayList<>();
            opener.add(TocBooks.Line.heading(Integer.toString(c), 40));
            opener.add(TocBooks.Line.spaced("Test Automation", 30, 20));
            opener.add(TocBooks.Line.heading("for Performance " + c, 30));
            for (int b = 0; b < 6; b++) {
                opener.add(TocBooks.Line.body("Opening text " + b + " of chapter " + c));
            }
            pages.add(opener);
            outline.add(new TocBooks.Bookmark("Chapter " + c + ": Test Automation for Performance " + c, 1,
                    chapterPages[c - 1]));
        }
        outline.add(0, new TocBooks.Bookmark("Front", 1, 1));
        // bookmarked after the first chapter, but on page 2
        outline.add(2, new TocBooks.Bookmark("Copyright", 1, 2));
        UUID id = upload(TocBooks.build("openers-" + System.nanoTime(), pages, outline, List.of()));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(tree.sections()).noneMatch(s -> s.pageBasis() == PageBasis.UNRESOLVED);
        for (int c = 1; c <= 4; c++) {
            Section chapter = section(tree, "Chapter " + c + ": Test Automation for Performance " + c);
            assertThat(chapter.startBasis()).isEqualTo(StartBasis.HEADING);
            assertThat(chapter.pdfPageStart()).isEqualTo(chapterPages[c - 1]);
        }
        Section copyright = section(tree, "Copyright");
        assertThat(copyright.pdfPageStart()).isEqualTo(2);
        assertThat(copyright.charStart()).isLessThan(section(tree, "Chapter 1: Test Automation for Performance 1")
                .charStart());
        assertCoversTheText(id, tree);
    }

    private int claims(UUID book, String stage) {
        return jdbc.queryForObject("SELECT claims FROM processing_job WHERE book_id = ? AND stage = ?", Integer.class,
                book, stage);
    }

    /**
     * A book extracted by an older output of the extractor (its job ran at an older stage version) is extracted again
     * on the next start, and the sections are built again from the new text: the text of the real books was extracted
     * before headings were kept on lines of their own, and nothing re-extracted them.
     */
    @Test
    void aBookExtractedWithAnOlderExtractorOutputIsExtractedAgain() throws Exception {
        Layout layout = book("stale-" + System.nanoTime(), PAGES, false, false);
        UUID id = upload(layout.pdf());
        engine.runUntilIdle();
        long generation = jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id);
        int mapClaims = claims(id, "SECTION_MAP");
        assertThat(jdbc.queryForObject("SELECT stage_version FROM processing_job WHERE book_id = ? "
                + "AND stage = 'EXTRACT_TEXT'", Integer.class, id)).isEqualTo(PdfTextExtractor.OUTPUT_VERSION);

        jdbc.update("UPDATE processing_job SET stage_version = 1 WHERE book_id = ? AND stage = 'EXTRACT_TEXT'", id);
        engine.enqueue(bookId(id), com.personallibrary.catalog.IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id))
                .isGreaterThan(generation);
        assertThat(claims(id, "SECTION_MAP")).isGreaterThan(mapClaims);
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertCoversTheText(id, tree(id));
    }
}
