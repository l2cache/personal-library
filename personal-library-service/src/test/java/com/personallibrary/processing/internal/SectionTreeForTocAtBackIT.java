package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;

import org.junit.jupiter.api.Test;

class SectionTreeForTocAtBackIT extends AbstractSectionIT {

    @Test
    void theTreeFollowsTheContentsAtTheBackThroughThePageLabels() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("sections-back-" + System.nanoTime(), true));
        engine.runUntilIdle();

        assertThat(jobStatuses(id).values()).containsOnly("DONE");
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        // 12 listed entries, the front pages before the first one and the contents pages themselves
        assertThat(tree.sections()).hasSize(14);
        Section front = tree.sections().get(0);
        assertThat(front.kind()).isEqualTo(Kind.FRONT_MATTER);
        assertThat(front.pageBasis()).isEqualTo(PageBasis.IMPLIED);
        assertThat(front.charStart()).isZero();
        assertThat(front.pdfPageEnd()).isEqualTo(2);
        Section contents = section(tree, "Contents");
        assertThat(contents.kind()).isEqualTo(Kind.CONTENTS);
        assertThat(contents.pdfPageStart()).isEqualTo(29);
        assertThat(contents.pdfPageEnd()).isEqualTo(30);

        Section chapter1 = section(tree, "Chapter 1 Memory");
        Section short1 = section(tree, "1.1 Short term memory");
        Section chapter2 = section(tree, "Chapter 2 Attention");
        // printed page 1 is PDF page 3 (two front pages); the printed label stays what the contents says
        assertThat(chapter1.pdfPageStart()).isEqualTo(3);
        assertThat(chapter1.printedPageLabel()).isEqualTo("1");
        assertThat(chapter1.pageBasis()).isEqualTo(PageBasis.LABEL);
        assertThat(chapter1.level()).isEqualTo(1);
        assertThat(short1.level()).isEqualTo(2);
        assertThat(short1.parentId()).isEqualTo(chapter1.id());
        assertThat(short1.pdfPageStart()).isEqualTo(6);
        // a chapter includes its sections: it ends where the next chapter starts
        assertThat(chapter1.charEnd()).isEqualTo(chapter2.charStart());
        assertThat(chapter1.pdfPageEnd()).isEqualTo(9);
        assertThat(chapter2.pdfPageStart()).isEqualTo(10);
        // the first section starts where its chapter starts' text goes on, never before it
        assertThat(short1.charStart()).isGreaterThan(chapter1.charStart());
        assertThat(short1.charEnd()).isEqualTo(section(tree, "1.2 Long term memory").charStart());

        // the last section before the contents does not swallow the contents pages
        Section index = section(tree, "Index");
        assertThat(index.pdfPageStart()).isEqualTo(28);
        assertThat(index.pdfPageEnd()).isEqualTo(28);
        assertThat(tree.sections()).allSatisfy(s -> assertThat(s.resolved()).isTrue());

        // the kinds come from the decision
        assertThat(chapter1.kind()).isEqualTo(Kind.CHAPTER);
        assertThat(short1.kind()).isEqualTo(Kind.SECTION);
        assertThat(section(tree, "Bibliography").kind()).isEqualTo(Kind.BIBLIOGRAPHY);
        assertThat(index.kind()).isEqualTo(Kind.INDEX);
        assertThat(index.kindBasis()).isEqualTo(KindBasis.DECISION);

        // every character of the book is in the own range of exactly one section
        assertCoversTheText(id, tree);
        // the tree belongs to the text generation it was computed from
        assertThat(tree.textGeneration()).isEqualTo(jdbc.queryForObject(
                "SELECT generation FROM book_text WHERE book_id = ?", Long.class, id));
    }

    @Test
    void withoutLabelsOneOffsetFromTheHeadingsPlacesThePages() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("sections-offset-" + System.nanoTime(), false));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        Section chapter3 = section(tree, "Chapter 3 Language");
        assertThat(chapter3.pdfPageStart()).isEqualTo(17);
        assertThat(chapter3.pageBasis()).isEqualTo(PageBasis.OFFSET);
        assertThat(stageSummary(id, "SECTION_MAP")).contains("page offset +2");
        // the offset gives the pages their printed labels, with a source of their own
        assertThat(jdbc.queryForObject("SELECT label_source FROM book_text WHERE book_id = ?", String.class, id))
                .isEqualTo("TOC_OFFSET");
        assertThat(jdbc.queryForList("""
                SELECT coalesce(printed_label, '-') FROM book_page_active WHERE book_id = ?
                AND page_no IN (2, 3, 10, 28, 29) ORDER BY page_no""", String.class, id))
                .containsExactly("-", "1", "8", "26", "-");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM book_page_active WHERE book_id = ? AND printed_label IS NOT NULL
                AND label_source <> 'TOC_OFFSET'""", Integer.class, id)).isZero();
    }

    @Test
    void aSectionWhosePageCannotBePlacedIsAnExplicitGap() throws Exception {
        // the contents name a printed page that does not exist in the book
        java.util.List<java.util.List<TocBooks.Line>> pages = new java.util.ArrayList<>();
        for (int p = 1; p <= 20; p++) {
            pages.add(p == 3 ? TocBooks.chapter(p, 18, "Chapter 1 Memory")
                    : p == 8 ? TocBooks.chapter(p, 18, "Chapter 2 Attention")
                    : p == 14 ? TocBooks.chapter(p, 18, "Chapter 3 Language") : TocBooks.prose(p));
        }
        pages.add(TocBooks.contents(true, TocBooks.entry("Chapter 1 Memory", "1"),
                TocBooks.entry("Chapter 2 Attention", "6"), TocBooks.entry("Chapter 3 Language", "12"),
                TocBooks.entry("Chapter 4 Lost", "400"), TocBooks.entry("Chapter 5 Morale", "15"),
                TocBooks.entry("Chapter 6 Emotion", "17")));
        pages.add(TocBooks.prose(21));
        byte[] pdf = TocBooks.build("sections-gap-" + System.nanoTime(), pages, java.util.List.of(),
                java.util.List.of(new TocBooks.Labels(2, org.apache.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_DECIMAL,
                        1)));
        UUID id = upload(pdf);
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        Section lost = section(tree, "Chapter 4 Lost");
        assertThat(lost.pageBasis()).isEqualTo(PageBasis.UNRESOLVED);
        assertThat(lost.pdfPageStart()).isNull();
        assertThat(lost.charStart()).isNull();
        assertThat(tree.ownRanges(lost)).isEmpty();
        assertThat(section(tree, "Chapter 3 Language").pageBasis()).isEqualTo(PageBasis.LABEL);
    }
}
