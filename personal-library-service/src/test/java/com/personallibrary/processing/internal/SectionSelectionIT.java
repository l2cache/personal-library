package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.PageBasis;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Which tree wins when several strategies have one, and what happens when the contents cannot be read. */
class SectionSelectionIT extends AbstractSectionIT {

    @Autowired
    ProcessingService processing;

    @Test
    void twinContentsPagesTheScrambledOneWinsTheScorerTheRightOneWinsTheTree() throws Exception {
        UUID id = upload(TocBooks.twinContents("twins-" + System.nanoTime()));
        engine.runUntilIdle();

        // the scorer is decisive for the page with the heading (PDF page 2): its numbers fit nothing
        var location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.ambiguous()).isFalse();
        assertThat(location.ranges()).containsExactly(new PageRange(2, 2));
        assertThat(location.candidates()).extracting(c -> c.fromPage()).contains(2, 5);

        // so the stage reads the next candidate (PDF page 5) and its entries place
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(section(tree, "Chapter 1 Memory").pdfPageStart()).isEqualTo(7);
        assertThat(section(tree, "Chapter 5 Emotion").pdfPageStart()).isEqualTo(18);
        assertThat(section(tree, "Chapter 5 Emotion").pageBasis()).isEqualTo(PageBasis.LABEL);
        String summary = stageSummary(id, "SECTION_MAP");
        assertThat(summary).contains("contents on PDF pages 2: ").contains("not usable")
                .contains("contents on PDF pages 5: 9 of 9 entries placed")
                .contains("chose the contents on PDF pages 5 (the only usable candidate)");
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(2);
        assertCoversTheText(id, tree);
    }

    @Test
    void aCoarseOutlineDoesNotSuppressARichPrintedContents() throws Exception {
        List<TocBooks.Bookmark> coarse = List.of(new TocBooks.Bookmark("Chapter 1 Memory", 1, 3),
                new TocBooks.Bookmark("Chapter 3 Language", 1, 17), new TocBooks.Bookmark("Index", 1, 28));
        UUID id = upload(TocBooks.contentsAtBack("coarse-outline-" + System.nanoTime(), true, coarse));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(titles(tree)).contains("1.1 Short term memory", "3.2 Meaning");
        String summary = stageSummary(id, "SECTION_MAP");
        assertThat(summary).contains("PDF outline: 3 of 3 entries placed, score 3.0")
                .contains("contents on PDF pages 29-30: 12 of 12 entries placed, score 12.0")
                .contains("chose the contents on PDF pages 29-30 (highest score)");
        assertThat(stageSummary(id, "TOC_LOCATE")).contains("a coarse PDF outline of 3 entries");
    }

    @Test
    void aRichOutlineNeedsNoParseCall() throws Exception {
        java.util.List<TocBooks.Bookmark> rich = new java.util.ArrayList<>();
        for (String[] entry : TocBooks.BACK_ENTRIES) {
            rich.add(new TocBooks.Bookmark(entry[0], Integer.parseInt(entry[1]), Integer.parseInt(entry[2]) + 2));
        }
        UUID id = upload(TocBooks.contentsAtBack("rich-outline-" + System.nanoTime(), true, rich));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("SKIPPED");
        assertThat(calls(id, "TOC_PARSE")).isZero();
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.OUTLINE);
    }

    @Test
    void contentsThatCannotBeReadFailTheirOwnStageButNotTheSectionMap() throws Exception {
        controls.outputCharacters = 10; // every answer is cut off, down to a single page
        UUID id = upload(TocBooks.contentsAtBack("unreadable-" + System.nanoTime(), true));
        for (int attempt = 0; attempt < 3; attempt++) {
            jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND status = 'PENDING'", id);
            engine.runUntilIdle();
        }

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = 'TOC_PARSE'",
                String.class, id)).contains("could not be read");
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        SectionTree tree = tree(id);
        // the chapter pages have large headings: the next fallback finds them
        assertThat(tree.source()).isEqualTo(SectionTree.Source.HEADINGS);
        assertThat(stageSummary(id, "SECTION_MAP")).contains("no parsed contents");
        assertCoversTheText(id, tree);

        // retrying the failed stage, now that the model answers, runs the section map again behind it
        controls.reset();
        engine.retryFailed(bookId(id));
        engine.runUntilIdle();

        assertThat(jobStatuses(id).values()).containsOnly("DONE");
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
    }

    @Test
    void aFailingKindDecisionKeepsTheTreeAndSaysWhichRuleDecided() throws Exception {
        controls.failSectionKind = true;
        UUID id = upload(TocBooks.contentsAtBack("kind-fails-" + System.nanoTime(), true));
        engine.runUntilIdle();
        // the degraded result is retried with the normal budget before it settles (see StageRecoveryIT)
        for (int attempt = 0; attempt < 2; attempt++) {
            jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND status = 'PENDING'", id);
            engine.runUntilIdle();
        }

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(section(tree, "Index").kind()).isEqualTo(SectionTree.Kind.INDEX);
        assertThat(tree.sections()).filteredOn(s -> s.pageBasis() != PageBasis.IMPLIED)
                .allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(SectionTree.KindBasis.HEURISTIC));
        assertThat(stageSummary(id, "SECTION_MAP")).contains("the kind decision failed (MODEL_VENDOR_UNAVAILABLE)");
        // nothing was stored as an answer, so the next run asks again
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stage_model_result WHERE book_id = ? "
                + "AND purpose = 'SECTION_KIND'", Integer.class, id)).isZero();
    }
}
