package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.model.ModelException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * EMBED against an embedding service that fails and recovers: an outage or a rate limit makes the book wait, a wrong
 * key fails the stage with a readable reason, a book without passages is "nothing to index", and a changed active
 * space shows its books as pending until they are embedded there.
 */
class EmbedWaitingIT extends AbstractSectionIT {

    @MockitoSpyBean
    SyncVectorProvider provider;
    @Autowired
    ProcessingStarter starter;

    @AfterEach
    void healTheService() {
        org.mockito.Mockito.reset(provider);
    }

    private UUID bookWithText(String marker) throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= 8; p++) {
            pages.add(TocBooks.prose(p));
            if (p % 4 == 1) {
                outline.add(new TocBooks.Bookmark("Part " + p, 1, p));
            }
        }
        return upload(TocBooks.build(marker, pages, outline, List.of()));
    }

    private void due(UUID book) {
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND stage = 'EMBED'", book);
    }

    @Test
    void anOutageMakesTheBookWaitWithoutFailingAndItFinishesWhenTheServiceIsBack() throws Exception {
        doThrow(ModelException.unavailable("the vendor is down")).when(provider).obtain(any(), any(), any());
        UUID id = bookWithText("wait-" + System.nanoTime());
        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");
        assertThat(stageSummary(id, "EMBED")).startsWith("Waiting").contains("not answering");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT waiting_since IS NOT NULL FROM processing_job WHERE book_id = ? "
                + "AND stage = 'EMBED'", Boolean.class, id)).isTrue();
        // a second and third try do not use up attempts either
        for (int i = 0; i < 4; i++) {
            due(id);
            engine.runUntilIdle();
        }
        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");

        org.mockito.Mockito.reset(provider);
        due(id);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT waiting_since IS NULL FROM processing_job WHERE book_id = ? "
                + "AND stage = 'EMBED'", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
    }

    @Test
    void waitingForLongerThanTheHorizonFailsTheStageWithItsReason() throws Exception {
        doThrow(new ModelException(HttpStatus.TOO_MANY_REQUESTS, "VENDOR_RATE_LIMITED", "rate limited"))
                .when(provider).obtain(any(), any(), any());
        UUID id = bookWithText("horizon-" + System.nanoTime());
        engine.runUntilIdle();
        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");

        jdbc.update("UPDATE processing_job SET waiting_since = now() - interval '13 hours', run_after = now() "
                + "WHERE book_id = ? AND stage = 'EMBED'", id);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                String.class, id)).contains("rate limited").contains("gave up");
    }

    @Test
    void aRejectedKeyFailsAtOnceWithAClearReasonAndRetryRecovers() throws Exception {
        doThrow(new ModelException(HttpStatus.UNAUTHORIZED, "VENDOR_AUTH_FAILED", "bad key"))
                .when(provider).obtain(any(), any(), any());
        UUID id = bookWithText("auth-" + System.nanoTime());
        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                String.class, id)).contains("rejected the API key").contains("Retry");

        org.mockito.Mockito.reset(provider);
        engine.retryFailed(bookId(id));
        engine.runUntilIdle();
        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
    }

    @Test
    void aBookWithATextLayerButNoPassageIsNothingToIndex() throws Exception {
        UUID id = bookWithText("empty-" + System.nanoTime());
        engine.runUntilIdle();
        jdbc.update("DELETE FROM chunk_embedding WHERE book_id = ?", id);
        jdbc.update("DELETE FROM chunk WHERE book_id = ?", id);
        jdbc.update("UPDATE chunk_set SET chunk_count = 0 WHERE book_id = ?", id);

        runAgain(id, "EMBED");

        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT empty FROM book_question_readiness WHERE book_id = ?",
                Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT questions_empty FROM book_card WHERE book_id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    void afterTheActiveSpaceChangesTheCardIsPendingUntilTheBookIsEmbeddedThere() throws Exception {
        UUID id = bookWithText("space-" + System.nanoTime());
        engine.runUntilIdle();
        assertThat(jdbc.queryForObject("SELECT questions_space IS NOT NULL FROM book_card WHERE book_id = ?",
                Boolean.class, id)).isTrue();

        // as at the first start after another space became active: the book has no vectors there
        jdbc.update("DELETE FROM chunk_embedding WHERE book_id = ?", id);
        starter.reconcileReadiness(bookId(id));

        assertThat(jdbc.queryForObject("SELECT questions_space IS NULL FROM book_card WHERE book_id = ?",
                Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isZero();

        starter.enqueueAll();
        engine.runUntilIdle();
        assertThat(jdbc.queryForObject("SELECT questions_space IS NOT NULL FROM book_card WHERE book_id = ?",
                Boolean.class, id)).isTrue();
    }
}
