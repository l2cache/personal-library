package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.TocLocation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AmbiguousTocPageDecisionIT extends AbstractSectionIT {

    @Autowired
    ProcessingService processing;

    /** Two contents-like pages: page 3 has page numbers all over the place, page 58 is the real, rising list. */
    static byte[] twoContentsLikeRuns(String marker) {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 60; p++) {
            pages.add(TocBooks.prose(p));
        }
        int[] scrambled = {57, 9, 33, 4, 48, 21, 12, 40, 6, 30, 51, 18, 2, 44};
        String[] fake = new String[14];
        String[] real = new String[14];
        for (int i = 0; i < 14; i++) {
            fake[i] = TocBooks.entry("Chapter " + (i + 1) + " Some chapter title", Integer.toString(scrambled[i]));
            real[i] = TocBooks.entry("Chapter " + (i + 1) + " Some chapter title", Integer.toString(5 + 4 * i));
        }
        pages.set(2, TocBooks.contents(true, fake));
        pages.set(57, TocBooks.contents(true, real));
        return TocBooks.build(marker, pages, List.of(), List.of());
    }

    @Test
    void anAmbiguousResultIsPutToOneDecisionAndTheRealContentsWin() throws Exception {
        UUID id = upload(twoContentsLikeRuns("ambiguous-" + System.nanoTime()));
        engine.runUntilIdle();

        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.ambiguous()).isTrue();
        assertThat(location.candidates()).extracting(TocLocation.Candidate::fromPage).containsExactly(3, 58);
        // the scorer's first choice is page 3; the decision found the real list on page 58
        assertThat(location.ranges()).containsExactly(new PageRange(58, 58));
        assertThat(location.decisionCallId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND mode = 'DECISION' "
                + "AND prompt_id = 'processing/toc-page'", Integer.class, id)).isEqualTo(1);
        assertThat(stageSummary(id, "TOC_LOCATE")).contains("chosen by a decision");
        assertThat(stageSummary(id, "TOC_PARSE")).contains("14 entries").contains("PDF pages 58");
    }

    @Test
    void theDecisionIsNotAskedAgainForTheSamePages() throws Exception {
        UUID id = upload(twoContentsLikeRuns("ambiguous-again-" + System.nanoTime()));
        engine.runUntilIdle();

        runAgain(id, "TOC_LOCATE");

        assertThat(calls(id, "TOC_PAGE")).isEqualTo(1);
        assertThat(processing.tocLocation(bookId(id)).orElseThrow().ranges()).containsExactly(new PageRange(58, 58));
    }

    @Test
    void pagesTheOwnerGaveAreNeverPutToADecision() throws Exception {
        UUID id = upload(twoContentsLikeRuns("ambiguous-user-" + System.nanoTime()), "\"tocPages\":\"58\"");
        engine.runUntilIdle();

        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.source()).isEqualTo(TocLocation.Source.USER);
        assertThat(location.ranges()).containsExactly(new PageRange(58, 58));
        assertThat(calls(id, "TOC_PAGE")).isZero();
    }

    @Test
    void aFailingDecisionKeepsTheScorersRunAndTheTreeStillUsesTheRealContents() throws Exception {
        controls.failTocPage = true;
        UUID id = upload(twoContentsLikeRuns("ambiguous-failing-" + System.nanoTime()));
        engine.runUntilIdle();
        // the degraded result is retried with the normal budget before it settles (see StageRecoveryIT)
        for (int attempt = 0; attempt < 2; attempt++) {
            jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND status = 'PENDING'", id);
            engine.runUntilIdle();
        }

        // the decision could not be asked: the scorer's first run (the scrambled page 3) is the located contents ...
        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(stageStatus(id, "TOC_LOCATE")).isEqualTo("DONE");
        assertThat(location.ranges()).containsExactly(new PageRange(3, 3));
        assertThat(stageSummary(id, "TOC_LOCATE")).contains("the decision failed");
        // ... it cannot be placed, so the next ranked candidate is read as well (this book has no headings to place
        // either list, so the tree falls back to blocks of pages and says what it tried)
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(stageSummary(id, "SECTION_MAP")).contains("contents on PDF pages 3").contains("not usable")
                .contains("contents on PDF pages 58");
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(2);
    }
}
