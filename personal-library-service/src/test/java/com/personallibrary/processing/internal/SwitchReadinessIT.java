package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.ModelException;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * While a switch fills the new space, what a book shows (ready for questions, ready for discovery) is still the active
 * space's: storing vectors of the filling space changes only that space's counts. Two vectors per request make the book
 * need several requests, and the vendor stops answering after the first one.
 */
@TestPropertySource(properties = "personal-library.indexing.embed-batch-texts=2")
class SwitchReadinessIT extends AbstractSectionIT {

    private static final String A = "stub/stub";
    private static final String B = "stub/stub-wide";

    @MockitoSpyBean
    SyncVectorProvider provider;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;

    @AfterEach
    void backToA() {
        org.mockito.Mockito.reset(provider);
        jdbc.update("UPDATE embedding_space SET status = 'INACTIVE' WHERE status <> 'INACTIVE'");
        jdbc.update("UPDATE embedding_space SET status = 'ACTIVE' WHERE key = ?", A);
    }

    private UUID book(String marker) throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= 12; p++) {
            pages.add(TocBooks.prose(p));
            if (p % 4 == 1) {
                outline.add(new TocBooks.Bookmark("Part " + p, 1, p));
            }
        }
        return upload(TocBooks.build(marker, pages, outline, List.of()));
    }

    private String questionSpace(UUID book) {
        return jdbc.queryForObject("SELECT space_key FROM book_question_readiness WHERE book_id = ?", String.class,
                book);
    }

    @Test
    void aBookHalfEmbeddedInTheFillingSpaceKeepsItsReadinessInTheActiveOne() throws Exception {
        UUID id = book("readiness-" + System.nanoTime());
        engine.runUntilIdle();
        long generation = jdbc.queryForObject("SELECT text_generation FROM chunk_set WHERE book_id = ?", Long.class, id);
        progress.setDiscoveryReadiness(bookId(id), A, generation, Instant.now(), 0, 0, 1);
        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk WHERE book_id = ?", Integer.class, id);
        assertThat(chunks).as("the book needs several requests of two texts").isGreaterThan(2);
        assertThat(questionSpace(id)).isEqualTo(A);

        AtomicInteger requestsInB = new AtomicInteger();
        doAnswer(call -> {
            EmbeddingSpace space = call.getArgument(1);
            if (B.equals(space.key()) && requestsInB.incrementAndGet() > 1) {
                throw ModelException.unavailable("the vendor stopped answering");
            }
            return call.callRealMethod();
        }).when(provider).obtain(any(), any(), any());
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());

        engine.runUntilIdle();

        // the first request of the filling space is stored, the job waits for the vendor
        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");
        int embeddedInB = jdbc.queryForObject("""
                SELECT embedded_chunks FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                WHERE b.book_id = ? AND s.key = ?""", Integer.class, id, B);
        assertThat(embeddedInB).isPositive().isLessThan(chunks);
        assertThat(spaces.active().key()).isEqualTo(A);
        assertThat(questionSpace(id)).isEqualTo(A);
        assertThat(jdbc.queryForObject("SELECT questions_space FROM book_card WHERE book_id = ?", String.class, id))
                .isEqualTo(A);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT discovery_ready_at IS NOT NULL FROM book_card WHERE book_id = ?",
                Boolean.class, id)).isTrue();

        // the vendor is back: the switch completes, readiness follows the new active space
        org.mockito.Mockito.reset(provider);
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND stage = 'EMBED'", id);
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(B);
        assertThat(questionSpace(id)).isEqualTo(B);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
    }

    @Test
    void aSwapThatWasNotMadeCannotBeForced() {
        EmbeddingSpace active = spaces.active();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> spaces.promote(active))
                .isInstanceOf(IllegalStateException.class);
        assertThat(spaces.active().key()).isEqualTo(A);
    }
}
