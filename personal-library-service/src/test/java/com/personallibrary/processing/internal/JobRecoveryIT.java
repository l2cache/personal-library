package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class JobRecoveryIT extends AbstractPipelineIT {

    @Autowired
    ProcessingStarter starter;
    @Autowired
    ProcessingProperties properties;

    /** Every stage is DONE, except TOC_PARSE, which is skipped for a book without contents pages. */
    private void assertEveryStageFinished(UUID id) {
        java.util.Map<String, String> expected = new java.util.TreeMap<>();
        registry.order().forEach(stage -> expected.put(stage.value(), "DONE"));
        expected.put("TOC_PARSE", "SKIPPED");
        assertThat(jobStatuses(id)).isEqualTo(expected);
    }

    @Test
    void expiredLeaseIsRetaken() throws Exception {
        UUID id = upload(TestBooks.numbered("recovery-" + System.nanoTime(), 8, 0));
        // a worker claimed EXTRACT_TEXT and died: RUNNING with a lease in the past
        jdbc.update("""
                UPDATE processing_job SET status = 'RUNNING', claims = 1, lease_owner = 'dead-worker',
                    lease_until = now() - interval '1 minute' WHERE book_id = ? AND stage = 'EXTRACT_TEXT'""", id);

        engine.runUntilIdle();

        assertEveryStageFinished(id);
        // a crashed worker is not a failure of the stage: no attempt is consumed, the takeover is counted apart
        assertThat(jdbc.queryForMap("SELECT attempts, claims, reclaims FROM processing_job WHERE book_id = ? "
                + "AND stage = 'EXTRACT_TEXT'", id)).containsEntry("attempts", 0).containsEntry("claims", 2)
                .containsEntry("reclaims", 1);
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void aLeaseThatIsStillValidIsNotTaken() throws Exception {
        UUID id = upload(TestBooks.numbered("lease-" + System.nanoTime(), 8, 0));
        jdbc.update("""
                UPDATE processing_job SET status = 'RUNNING', claims = 1, lease_owner = 'other-worker',
                    lease_until = now() + interval '10 minutes' WHERE book_id = ? AND stage = 'EXTRACT_TEXT'""", id);
        // park the other books' work so only this book is observed
        engine.runUntilIdle();

        assertThat(jobStatuses(id)).containsEntry("EXTRACT_TEXT", "RUNNING").containsEntry("PAGE_LABELS", "PENDING")
                .containsEntry("TOC_LOCATE", "PENDING");
        assertThat(indexingStatus(id)).isEqualTo("RUNNING");
    }

    @Test
    void aJobThatKeepsDyingEndsFailedAndCanBeRetried() throws Exception {
        UUID id = upload(TestBooks.numbered("exhausted-" + System.nanoTime(), 8, 0));
        jdbc.update("""
                UPDATE processing_job SET status = 'RUNNING', claims = ?, reclaims = ?, lease_owner = 'dead-worker',
                    lease_until = now() - interval '1 minute' WHERE book_id = ? AND stage = 'EXTRACT_TEXT'""",
                properties.maxReclaims(), properties.maxReclaims(), id);

        engine.runUntilIdle();

        // the stage ends FAILED, the stages behind it are blocked (and no longer scanned by the claim query)
        assertThat(jobStatuses(id)).containsEntry("EXTRACT_TEXT", "FAILED").containsEntry("PAGE_LABELS", "BLOCKED")
                .containsEntry("TOC_LOCATE", "BLOCKED");
        assertThat(indexingStatus(id)).isEqualTo("FAILED");

        mvc.perform(post("/api/books/" + id + "/processing/retry")).andExpect(status().isOk())
                .andExpect(jsonPath("$.stages[?(@.stage=='EXTRACT_TEXT')].status").value("PENDING"));
        engine.runUntilIdle();

        assertEveryStageFinished(id);
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void aStageThatThrowsIsRetriedWithBackoffAndThenFails() throws Exception {
        UUID id = upload(TestBooks.numbered("throws-" + System.nanoTime(), 8, 0));
        // PAGE_LABELS needs book_text; with EXTRACT_TEXT marked DONE but no text the stage throws
        jdbc.update("UPDATE processing_job SET status = 'DONE' WHERE book_id = ? AND stage = 'EXTRACT_TEXT'", id);

        engine.runUntilIdle();

        assertThat(jobStatuses(id)).containsEntry("PAGE_LABELS", "PENDING");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = "
                + "'PAGE_LABELS'", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = "
                + "'PAGE_LABELS'", String.class, id)).contains("was not extracted");
        assertThat(jdbc.queryForObject("SELECT run_after > now() FROM processing_job WHERE book_id = ? AND stage = "
                + "'PAGE_LABELS'", Boolean.class, id)).isTrue();

        // after the last attempt the job is FAILED and the book says so
        jdbc.update("UPDATE processing_job SET run_after = now(), attempts = ? WHERE book_id = ? AND stage = "
                + "'PAGE_LABELS'", properties.maxAttempts() - 1, id);
        engine.runUntilIdle();
        assertThat(jobStatuses(id)).containsEntry("PAGE_LABELS", "FAILED");
        assertThat(indexingStatus(id)).isEqualTo("FAILED");
    }

    @Test
    void existingBooksWithoutJobsGetThemAtStartup() throws Exception {
        UUID id = upload(TestBooks.numbered("legacy-" + System.nanoTime(), 8, 0));
        jdbc.update("DELETE FROM processing_job WHERE book_id = ?", id);
        jdbc.update("UPDATE book SET indexing_status = 'PENDING' WHERE id = ?", id);

        starter.enqueueAll();
        engine.runUntilIdle();

        assertEveryStageFinished(id);
        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(IndexingMode.valueOf(jdbc.queryForObject("SELECT mode FROM processing_job WHERE book_id = ? "
                + "LIMIT 1", String.class, id))).isEqualTo(IndexingMode.SYNC);
    }
}
