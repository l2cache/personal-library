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
}
