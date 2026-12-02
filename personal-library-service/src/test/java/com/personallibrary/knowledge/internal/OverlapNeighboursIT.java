package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The nearest chunks per anchor that the index search takes grow with the library: one per 1,000 chunks of the books that have embeddings in the space (ready or not),
 * between {@code overlap-neighbours} and {@code overlap-neighbours-max}; the result line says how many were taken.
 */
class OverlapNeighboursIT extends AbstractKnowledgeIT {

    @Autowired
    OverlapStage stage;
    @Autowired
    KnowledgeProperties properties;

    @AfterEach
    void reset() {
        properties.setOverlapNeighbours(KnowledgeProperties.DEFAULT_OVERLAP_NEIGHBOURS);
        properties.setOverlapNeighboursMax(KnowledgeProperties.DEFAULT_OVERLAP_NEIGHBOURS_MAX);
        properties.setOverlapSearch(KnowledgeProperties.OverlapSearch.INDEX);
    }

    @Test
    void theNumberOfNeighboursGrowsWithTheChunksOfTheReadyBooksWithinTheSettings() throws Exception {
        UUID book = book("Neighbours " + System.nanoTime(), null, chapter("Only", lore(900, "nb")));
        engine.runUntilIdle();
        assertThat(stageSummary(book, "OVERLAP")).contains("the 200 nearest chunks of each anchor");
        var space = spaces.active();

        assertThat(stage.neighbours(space)).as("a small library: the least").isEqualTo(200);
        jdbc.update("UPDATE chunk_set SET chunk_count = 450000 WHERE book_id = ?", book);
        assertThat(stage.neighbours(space)).as("one per 1,000 chunks").isEqualTo(450);
        // the chunks of a book that has embeddings but is not ready (an import in progress) count too
        jdbc.update("UPDATE chunk_set SET chunk_count = 10 WHERE book_id = ?", book);
        UUID importing = book("Importing " + System.nanoTime(), null, chapter("Not yet", lore(900, "imp")));
        jdbc.update("UPDATE processing_job SET run_after = now() + interval '1 day' WHERE book_id = ?", importing);
        jdbc.update("UPDATE chunk_set SET chunk_count = 700000 WHERE book_id = ?", importing);
        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", importing)).isZero();
        assertThat(stage.neighbours(space)).as("a book that is not ready counts").isEqualTo(700);
        jdbc.update("UPDATE book_embedding_state SET embedded_chunks = 0, ready_at = NULL WHERE book_id = ?", importing);
        assertThat(stage.neighbours(space)).as("a book with no embedding in the space does not").isEqualTo(200);
        jdbc.update("UPDATE chunk_set SET chunk_count = 450000 WHERE book_id = ?", book);
        jdbc.update("UPDATE chunk_set SET chunk_count = 3000000 WHERE book_id = ?", book);
        assertThat(stage.neighbours(space)).as("at most the maximum").isEqualTo(1000);
        properties.setOverlapNeighboursMax(300);
        assertThat(stage.neighbours(space)).isEqualTo(300);
        properties.setOverlapNeighbours(2000);
        assertThat(stage.neighbours(space)).as("never fewer than the least").isEqualTo(2000);

        properties.setOverlapSearch(KnowledgeProperties.OverlapSearch.EXACT);
        start(book);
        engine.runUntilIdle();
        properties.setOverlapSearch(KnowledgeProperties.OverlapSearch.INDEX);
        assertThat(stageSummary(book, "OVERLAP")).contains("from the exact search");
    }
}
