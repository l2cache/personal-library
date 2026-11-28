package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Chunking and embedding with the stub vendor: stages, readiness, and no new request when nothing changed. */
class SyncIndexingIT extends AbstractSectionIT {

    private UUID bookWithOutline(String marker) throws Exception {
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

    @Test
    void aBookIsChunkedEmbeddedAndReady() throws Exception {
        UUID id = bookWithOutline("sync-" + System.nanoTime());
        engine.runUntilIdle();

        assertThat(stageStatus(id, "CHUNK")).isEqualTo("DONE");
        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk WHERE book_id = ?", Integer.class, id);
        assertThat(chunks).isPositive();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM chunk_embedding e JOIN chunk c ON c.id = e.chunk_id WHERE c.book_id = ?""",
                Integer.class, id)).isEqualTo(chunks);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM book_embedding_state WHERE book_id = ? AND ready_at IS NOT NULL""",
                Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = 'EMBED_CHUNKS'""", Integer.class, id))
                .isPositive();
        assertThat(stageSummary(id, "EMBED")).contains("embedded");
    }

    @Test
    void chunkingAgainCostsNoEmbeddingRequest() throws Exception {
        UUID id = bookWithOutline("again-" + System.nanoTime());
        engine.runUntilIdle();
        int before = calls(id, "EMBED_CHUNKS");
        List<UUID> ids = jdbc.queryForList("SELECT id FROM chunk WHERE book_id = ? ORDER BY ordinal", UUID.class, id);

        runAgain(id, "SECTION_MAP");

        assertThat(calls(id, "EMBED_CHUNKS")).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT id FROM chunk WHERE book_id = ? ORDER BY ordinal", UUID.class, id))
                .isEqualTo(ids);
        assertThat(stageSummary(id, "EMBED")).contains("no embedding request");
    }

    @Test
    void aBookWithoutVectorsInTheActiveSpaceIsEmbeddedAgainAtTheNextEnqueue() throws Exception {
        UUID id = bookWithOutline("space-" + System.nanoTime());
        engine.runUntilIdle();
        int before = calls(id, "EMBED_CHUNKS");
        // as if another space had just become active: this book has no vectors there yet
        jdbc.update("DELETE FROM chunk_embedding WHERE book_id = ?", id);
        jdbc.update("DELETE FROM book_embedding_state WHERE book_id = ?", id);
        jdbc.update("DELETE FROM book_question_readiness WHERE book_id = ?", id);

        engine.enqueue(bookId(id), com.personallibrary.catalog.IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(calls(id, "EMBED_CHUNKS")).isGreaterThan(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
    }

    @Test
    void enqueueingAFullyIndexedBookAgainQueuesNothing() throws Exception {
        UUID id = bookWithOutline("restart-" + System.nanoTime());
        engine.runUntilIdle();
        int before = calls(id, "EMBED_CHUNKS");
        String statuses = jobStatuses(id).toString();

        engine.enqueue(bookId(id), com.personallibrary.catalog.IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(jobStatuses(id).toString()).isEqualTo(statuses);
        assertThat(calls(id, "EMBED_CHUNKS")).isEqualTo(before);
    }

    @Test
    void chunksCutWithOtherSettingsAreCutAgainAndKeepWhatDidNotChange() throws Exception {
        UUID id = bookWithOutline("settings-" + System.nanoTime());
        engine.runUntilIdle();
        jdbc.update("UPDATE chunk_set SET fingerprint = 'old' WHERE book_id = ?", id);
        int before = calls(id, "EMBED_CHUNKS");

        engine.enqueue(bookId(id), com.personallibrary.catalog.IndexingMode.SYNC);
        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT fingerprint FROM chunk_set WHERE book_id = ?", String.class, id))
                .isNotEqualTo("old");
        assertThat(calls(id, "EMBED_CHUNKS")).isEqualTo(before);
        assertThat(stageSummary(id, "CHUNK")).contains("kept");
    }
}
