package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A book whose OVERLAP finds every place of the turn taken (one place, as set here) gives its worker back: the job is queued again
 * without an attempt, its summary says what it waits for, the other stages of the book run, and when the turn is released
 * the job is due at once and runs.
 */
class OverlapTurnIT extends AbstractKnowledgeIT {

    @Autowired
    KnowledgeLocks locks;
    @Autowired
    KnowledgeProperties properties;

    @AfterEach
    void resetConcurrency() {
        properties.setOverlapConcurrency(KnowledgeProperties.DEFAULT_OVERLAP_CONCURRENCY);
    }

    @Test
    void aBusyTurnDefersTheJobWithoutAnAttemptAndTheWorkerRunsOtherStages() throws Exception {
        properties.setOverlapConcurrency(1);
        String suffix = Long.toString(System.nanoTime());
        BookId other = new BookId(UUID.randomUUID());
        locks.overlap.enter(other);
        UUID b;
        try {
            b = book("Turn B " + suffix, null, chapter("Only B", lore(900, "bb")));

            engine.runUntilIdle();

            assertThat(stageStatus(b, "LINK_KNOWLEDGE")).as("the worker went on to other stages").isEqualTo("DONE");
            assertThat(stageStatus(b, "OVERLAP")).isEqualTo("PENDING");
            var job = jdbc.queryForMap("SELECT attempts, summary, error, run_after > now() AS later, waiting_since"
                    + " FROM processing_job WHERE book_id = ? AND stage = 'OVERLAP'", b);
            assertThat(job.get("attempts")).as("no attempt used").isEqualTo(0);
            assertThat((String) job.get("summary")).startsWith("Waiting for its turn");
            assertThat(job.get("error")).isNull();
            assertThat(job.get("later")).isEqualTo(true);
            assertThat(job.get("waiting_since")).as("not an outside service: no horizon").isNull();
            assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", b)).isZero();
        } finally {
            locks.overlap.leave(other);
        }

        assertThat(count("SELECT count(*) FROM processing_job WHERE book_id = ? AND stage = 'OVERLAP'"
                + " AND run_after <= now()", b)).as("the release made the waiting job due").isEqualTo(1);
        engine.runUntilIdle();

        assertThat(stageStatus(b, "OVERLAP")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", b)).isEqualTo(1);
        assertThat(count("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'OVERLAP'", b)).isZero();
    }
}
