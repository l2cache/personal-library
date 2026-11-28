package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.ProcessingView;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.StageKey;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What a restart, a retry and a vendor outage do to stages that already ran: a failed stage at the current code version
 * stays failed until it is retried, a stage that completes late makes the stages that worked around it run again, and
 * a degraded result is retried and recoverable.
 */
class StageRecoveryIT extends AbstractSectionIT {

    @Autowired
    ProcessingService processing;
    @Autowired
    JobRepository jobs;

    private int claims(UUID book, String stage) {
        return jdbc.queryForObject("SELECT claims FROM processing_job WHERE book_id = ? AND stage = ?", Integer.class,
                book, stage);
    }

    private void runDue(UUID book) {
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND status = 'PENDING'", book);
        engine.runUntilIdle();
    }

    /** A book whose contents cannot be parsed: TOC_PARSE ends FAILED, SECTION_MAP DONE with a fallback tree. */
    private UUID bookWithAFailedParse() throws Exception {
        controls.outputCharacters = 10;
        UUID id = upload(TocBooks.contentsAtBack("failed-parse-" + System.nanoTime(), true));
        for (int attempt = 0; attempt < 3; attempt++) {
            runDue(id);
        }
        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("FAILED");
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        return id;
    }

    @Test
    void aStageThatFailedAtTheCurrentVersionIsNotQueuedAgainByARestart() throws Exception {
        UUID id = bookWithAFailedParse();
        int parseCalls = calls(id, "TOC_PARSE");
        int parseClaims = claims(id, "TOC_PARSE");
        assertThat(jdbc.queryForObject("SELECT stage_version FROM processing_job WHERE book_id = ? "
                + "AND stage = 'TOC_PARSE'", Integer.class, id)).isEqualTo(registry.version(StageKey.TOC_PARSE));

        // what happens at every start of the application and at every upload: the jobs are queued, outdated ones run
        engine.enqueue(bookId(id), IndexingMode.SYNC);
        engine.enqueue(bookId(id), IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("FAILED");
        assertThat(claims(id, "TOC_PARSE")).isEqualTo(parseClaims);
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(parseCalls);
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
    }

    @Test
    void aStageThatFailedAtAnOlderVersionRunsAgainOnARestart() throws Exception {
        UUID id = bookWithAFailedParse();
        controls.reset();
        jdbc.update("UPDATE processing_job SET stage_version = 1 WHERE book_id = ? AND stage = 'TOC_PARSE'", id);

        engine.enqueue(bookId(id), IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
    }

    @Test
    void aRecoveredParseRebuildsTheSectionTreeExactlyOnce() throws Exception {
        UUID id = bookWithAFailedParse();
        assertThat(claims(id, "SECTION_MAP")).isEqualTo(1);
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.HEADINGS);

        controls.reset();
        processing.retry(bookId(id));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(claims(id, "SECTION_MAP")).isEqualTo(2);
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
        // and not again
        engine.enqueue(bookId(id), IndexingMode.SYNC);
        engine.runUntilIdle();
        assertThat(claims(id, "SECTION_MAP")).isEqualTo(2);
    }

    @Test
    void aParseThatCompletesWhileTheSectionMapRunsMakesTheSectionMapRunAgain() throws Exception {
        UUID id = bookWithAFailedParse();
        controls.reset();
        // SECTION_MAP is running (its worker holds the lease) while the retry of TOC_PARSE runs and succeeds
        jdbc.update("""
                UPDATE processing_job SET status = 'RUNNING', claims = claims + 1, lease_owner = 'test',
                    lease_until = now() + interval '1 minute', started_at = now() - interval '1 minute',
                    finished_at = NULL WHERE book_id = ? AND stage = 'SECTION_MAP'""", id);
        processing.retry(bookId(id));
        engine.runUntilIdle();
        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("RUNNING");
        int claims = claims(id, "SECTION_MAP");
        var running = new JobRepository.ClaimedJob(jdbc.queryForObject(
                "SELECT id FROM processing_job WHERE book_id = ? AND stage = 'SECTION_MAP'", UUID.class, id),
                bookId(id), StageKey.SECTION_MAP, IndexingMode.SYNC, claims, 0, UUID.randomUUID(), "test");

        assertThat(jobs.finish(running, "DONE", "built on the old parse", 2, null, List.of(StageKey.TOC_PARSE))).isTrue();

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("PENDING");
        engine.runUntilIdle();
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
    }

    private String degradedReason(UUID book, String stage) {
        return jdbc.queryForObject("SELECT degraded_reason FROM processing_job WHERE book_id = ? AND stage = ?",
                String.class, book, stage);
    }

    @Test
    void aVendorOutageDuringTheKindDecisionIsRetriedThenSettlesDegradedAndTheBookIsReady() throws Exception {
        controls.failSectionKind = true;
        UUID id = upload(TocBooks.contentsAtBack("degraded-" + System.nanoTime(), true));
        engine.runUntilIdle();

        // the first attempt ended degraded and waits for its retry; the tree is already there
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("PENDING");
        assertThat(degradedReason(id, "SECTION_MAP")).contains("kind decision failed");
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
        runDue(id);
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("PENDING");
        runDue(id);

        // the attempts are spent: DONE, still marked, the book is ready and shows it
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(degradedReason(id, "SECTION_MAP")).contains("MODEL_VENDOR_UNAVAILABLE");
        assertThat(indexingStatus(id)).isEqualTo("READY");
        ProcessingView view = processing.view(bookId(id));
        assertThat(view.stages()).filteredOn(s -> s.stage().equals(StageKey.SECTION_MAP))
                .singleElement().satisfies(s -> assertThat(s.degradedReason()).contains("kind decision failed"));
        assertThat(view.stages()).filteredOn(s -> !s.stage().equals(StageKey.SECTION_MAP))
                .allSatisfy(s -> assertThat(s.degradedReason()).isNull());
        assertThat(tree(id).sections()).filteredOn(s -> s.pageBasis() != SectionTree.PageBasis.IMPLIED)
                .allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(KindBasis.HEURISTIC));

        // the retry runs it again; the vendor answers now
        controls.reset();
        processing.retry(bookId(id));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(degradedReason(id, "SECTION_MAP")).isNull();
        assertThat(tree(id).sections()).filteredOn(s -> s.pageBasis() != SectionTree.PageBasis.IMPLIED)
                .allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(KindBasis.DECISION));
    }

    @Test
    void anOutageThatEndsDuringTheAutomaticRetriesLeavesNothingDegraded() throws Exception {
        controls.failSectionKind = true;
        UUID id = upload(TocBooks.contentsAtBack("recovers-" + System.nanoTime(), true));
        engine.runUntilIdle();
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("PENDING");

        controls.reset();
        runDue(id);

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(degradedReason(id, "SECTION_MAP")).isNull();
        assertThat(tree(id).sections()).filteredOn(s -> s.pageBasis() != SectionTree.PageBasis.IMPLIED)
                .allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(KindBasis.DECISION));
    }

    @Test
    void aFailedContentsPageDecisionIsRetriedAndMarksTheLocationDegraded() throws Exception {
        controls.failTocPage = true;
        UUID id = upload(AmbiguousTocPageDecisionIT.twoContentsLikeRuns("twin-degraded-" + System.nanoTime()));
        engine.runUntilIdle();
        runDue(id);
        runDue(id);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_LOCATE")).isEqualTo("DONE");
        assertThat(degradedReason(id, "TOC_LOCATE")).contains("contents-page decision failed");

        controls.reset();
        processing.retry(bookId(id));
        engine.runUntilIdle();

        assertThat(degradedReason(id, "TOC_LOCATE")).isNull();
        assertThat(jobStatuses(id).values()).containsOnly("DONE");
    }
}
