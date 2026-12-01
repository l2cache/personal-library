package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.PageBasis;

import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.junit.jupiter.api.Test;

class OutlineFallbackIT extends AbstractSectionIT {

    @Test
    void theOutlineBecomesTheTreeWithoutAParseCall() throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 24; p++) {
            pages.add(TocBooks.prose(p));
        }
        pages.set(2, TocBooks.chapter(3, 18, "Preface"));
        pages.set(4, TocBooks.chapter(5, 18, "Chapter 1 Memory"));
        pages.set(8, TocBooks.chapter(9, 14, "1.1 Short term"));
        pages.set(11, TocBooks.chapter(12, 18, "Chapter 2 Attention"));
        pages.set(21, TocBooks.chapter(22, 18, "Index"));
        byte[] pdf = TocBooks.build("outline-" + System.nanoTime(), pages, List.of(
                new TocBooks.Bookmark("Preface", 1, 3), new TocBooks.Bookmark("Chapter 1 Memory", 1, 5),
                new TocBooks.Bookmark("1.1 Short term", 2, 9), new TocBooks.Bookmark("Chapter 2 Attention", 1, 12),
                new TocBooks.Bookmark("Index", 1, 22)),
                List.of(new TocBooks.Labels(0, PDPageLabelRange.STYLE_ROMAN_LOWER, 1),
                        new TocBooks.Labels(4, PDPageLabelRange.STYLE_DECIMAL, 1)));
        UUID id = upload(pdf);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("SKIPPED");
        assertThat(calls(id, "TOC_PARSE")).isZero();
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.OUTLINE);
        assertThat(titles(tree)).containsExactly("Front matter", "Preface", "Chapter 1 Memory", "1.1 Short term",
                "Chapter 2 Attention", "Index");
        var chapter1 = section(tree, "Chapter 1 Memory");
        assertThat(chapter1.pdfPageStart()).isEqualTo(5);
        assertThat(chapter1.pageBasis()).isEqualTo(PageBasis.OUTLINE);
        assertThat(chapter1.printedPageLabel()).isEqualTo("1");
        assertThat(section(tree, "Preface").printedPageLabel()).isEqualTo("iii");
        assertThat(section(tree, "1.1 Short term").parentId()).isEqualTo(chapter1.id());
        assertThat(section(tree, "Preface").kind()).isEqualTo(Kind.FRONT_MATTER);
        assertThat(section(tree, "Index").kind()).isEqualTo(Kind.INDEX);
        assertThat(calls(id, "SECTION_KIND")).isEqualTo(1);
    }

    @Test
    void controlCharactersInOutlineTitlesNeverReachTheDatabase() throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 24; p++) {
            pages.add(TocBooks.prose(p));
        }
        pages.set(4, TocBooks.chapter(5, 18, "Chapter 1 Memory"));
        pages.set(11, TocBooks.chapter(12, 18, "Chapter 2 Attention"));
        pages.set(21, TocBooks.chapter(22, 18, "Index"));
        byte[] pdf = TocBooks.build("nul-" + System.nanoTime(), pages, List.of(
                new TocBooks.Bookmark("Chap\u0000ter 1 M\u0001emory\u001f", 1, 5),
                // UTF-16 read as single bytes
                new TocBooks.Bookmark("C\u0000h\u0000a\u0000p\u0000t\u0000e\u0000r\u0000 \u00002\u0000 "
                        + "\u0000A\u0000t\u0000t\u0000e\u0000n\u0000t\u0000i\u0000o\u0000n\u0000", 1, 12),
                new TocBooks.Bookmark("\u0000Index\u0000", 1, 22)), List.of());
        UUID id = upload(pdf);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        SectionTree tree = tree(id);
        assertThat(titles(tree)).containsExactly("Front matter", "Chapter 1 Memory", "Chapter 2 Attention", "Index");
        assertThat(section(tree, "Chapter 1 Memory").pdfPageStart()).isEqualTo(5);
    }

    @Test
    void headingsByFontSizeAreTheNextFallback() throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 16; p++) {
            pages.add(TocBooks.prose(p));
        }
        pages.set(1, TocBooks.chapter(2, 22, "Memory"));
        pages.set(2, TocBooks.chapter(3, 15, "Short term"));
        pages.set(6, TocBooks.chapter(7, 22, "Attention"));
        pages.set(11, TocBooks.chapter(12, 22, "Language"));
        UUID id = upload(TocBooks.build("headings-" + System.nanoTime(), pages, List.of(), List.of()));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.HEADINGS);
        assertThat(titles(tree)).containsExactly("Front matter", "Memory", "Short term", "Attention", "Language");
        assertThat(section(tree, "Memory").pageBasis()).isEqualTo(PageBasis.SCAN);
        assertThat(section(tree, "Short term").level()).isEqualTo(2);
        assertThat(section(tree, "Language").pdfPageStart()).isEqualTo(12);
        assertThat(section(tree, "Language").pdfPageEnd()).isEqualTo(16);
    }
}
