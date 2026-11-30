package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * A book indexed in BATCH mode: usable while the batches are pending, ready without any action when they end, and the
 * decisions stay online.
 */
class BatchIndexingIT extends AbstractBatchIT {

    @Test
    void aBatchBookIsCatalogReadyAndReadableWhileIndexingIsPendingAndThenBecomesReady() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("batch-" + System.nanoTime(), true));

        engine.runUntilIdle();

        // the contents were sent to a vendor batch, not asked online
        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("AWAITING_BATCH");
        assertThat(indexingStatus(id)).isEqualTo("AWAITING_BATCH");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "SUBMITTED")).isEqualTo(1);
        assertThat(callRows(id, "TOC_PARSE", "ONLINE", "SUCCEEDED")).isZero();
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("PENDING");
        // the book is usable meanwhile: catalog, reader (pages), download
        mvc.perform(get("/api/books/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("AWAITING_BATCH"))
                .andExpect(jsonPath("$.indexingMode").value("BATCH"));
        mvc.perform(get("/api/books/" + id + "/pages")).andExpect(status().isOk());
        mvc.perform(get("/api/books/" + id + "/file")).andExpect(status().isOk());
        mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.stages[?(@.stage=='TOC_PARSE')].batch.vendor").value("stub"))
                .andExpect(jsonPath("$.stages[?(@.stage=='TOC_PARSE')].batch.requests").value(1));
        // an idle engine does not use an attempt on a waiting stage
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'TOC_PARSE'",
                Integer.class, id)).isZero();

        turn(); // the contents answer arrives; the sections, the chunks follow and the embeddings go to a batch

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageSummary(id, "TOC_PARSE")).contains("12 entries").contains("batch");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "SUCCEEDED")).isEqualTo(1);
        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        assertThat(indexingStatus(id)).isEqualTo("AWAITING_BATCH");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isZero();

        turn(); // the embeddings arrive: ready for questions with no action of the owner

        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk WHERE book_id = ?", Integer.class, id);
        assertThat(chunks).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chunk_embedding WHERE book_id = ?", Integer.class, id))
                .isEqualTo(chunks);
        // every request and result is in the call log with the batch and the tokens of the batch result
        assertThat(callRows(id, "EMBED_CHUNKS", "BATCH", "SUCCEEDED")).isPositive();
        assertThat(callRows(id, "EMBED_CHUNKS", "BATCH", "SUBMITTED")).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE book_id = ? AND mode = 'BATCH' AND model_batch_id IS NOT NULL
                    AND batch_custom_id IS NOT NULL AND input_tokens > 0""", Integer.class, id)).isPositive();
        assertThat(stageSummary(id, "EMBED")).contains("batch API");
        assertThat(batchStatuses(id, "EMBED")).containsOnly("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM model_batch WHERE book_id = ? AND stage NOT IN ('CLASSIFY', 'EXTRACT_KNOWLEDGE') AND consumed_at IS NULL",
                Integer.class, id)).isZero();
        // the decisions of the section map are online, never batched
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE book_id = ? AND role = 'classification' AND mode = 'BATCH'""",
                Integer.class, id)).isZero();
    }

    @Test
    void aBookIndexedInSyncModeNeverTouchesABatch() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("nobatch-" + System.nanoTime(), true));

        engine.runUntilIdle();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM model_batch WHERE book_id = ?", Integer.class, id))
                .isZero();
    }

    @Test
    void anOutlineBookNeedsNoBatchForItsContentsButEmbedsThroughOne() throws Exception {
        UUID id = uploadBatch(TocBooks.build("outline-" + System.nanoTime(), java.util.stream.IntStream
                .rangeClosed(1, 12).mapToObj(TocBooks::prose).toList(),
                java.util.List.of(new TocBooks.Bookmark("Part 1", 1, 1), new TocBooks.Bookmark("Part 2", 1, 5),
                        new TocBooks.Bookmark("Part 3", 1, 9)),
                java.util.List.of()));

        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("SKIPPED");
        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        turn();
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }
}
