package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * The lifecycle of vendor batches under a book: splitting into several batches, partial failure, expiry, a lost
 * submit, a refused submit, results that come back in another order, applying a result twice and switching the book to
 * synchronous indexing. Embedding requests hold two chunks and a stub batch one request, so a small book needs
 * several of both.
 */
@TestPropertySource(properties = { "personal-library.indexing.embed-batch-texts=2",
        "personal-library.models.stub.batch-max-requests=1" })
class BatchLifecycleIT extends AbstractBatchIT {

    @Autowired
    EmbedStage embedStage;
    @Autowired
    EmbeddingGateway embeddings;

    /** An outline book: no contents batch, so the embeddings are the only batch work. */
    private UUID outlineBook(boolean batch) throws Exception {
        byte[] pdf = TocBooks.build("life-" + System.nanoTime(),
                java.util.stream.IntStream.rangeClosed(1, 12).mapToObj(TocBooks::prose).toList(),
                List.of(new TocBooks.Bookmark("Part 1", 1, 1), new TocBooks.Bookmark("Part 2", 1, 5),
                        new TocBooks.Bookmark("Part 3", 1, 9)),
                List.of());
        return batch ? uploadBatch(pdf) : upload(pdf);
    }

    private int chunks(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM chunk WHERE book_id = ?", Integer.class, id);
    }

    private int embedded(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM chunk_embedding WHERE book_id = ?", Integer.class, id);
    }

    private int requestedTexts(UUID id, String status) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(cardinality(i.refs)), 0)::int FROM model_batch_item i
                JOIN model_batch b ON b.id = i.batch_id WHERE b.book_id = ? AND b.stage = 'EMBED' AND i.status = ?""",
                Integer.class, id, status);
    }

    @Test
    void aLargerSetIsSplitIntoBatchesWithinTheVendorLimit() throws Exception {
        UUID id = outlineBook(true);

        engine.runUntilIdle();

        int requests = jdbc.queryForObject("""
                SELECT count(*) FROM model_batch_item i JOIN model_batch b ON b.id = i.batch_id
                WHERE b.book_id = ? AND b.stage = 'EMBED'""", Integer.class, id);
        assertThat(requests).as("the test book needs several requests").isGreaterThan(1);
        List<Integer> sizes = jdbc.queryForList("SELECT request_count FROM model_batch WHERE book_id = ?",
                Integer.class, id);
        assertThat(sizes).hasSizeGreaterThan(1).allMatch(n -> n <= 1);
        assertThat(sizes.stream().mapToInt(Integer::intValue).sum()).isEqualTo(requests);

        turn();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
    }

    @Test
    void onlyTheRequestsThatFailedAreAskedAgain() throws Exception {
        UUID id = outlineBook(true);
        stub.failNextRequests(1);

        turn(); // round 1: one request failed at the vendor, the others are stored and the failed one goes again

        assertThat(callRows(id, "EMBED_CHUNKS", "BATCH", "ERROR")).isEqualTo(1);
        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        assertThat(embedded(id)).isLessThan(chunks(id)).isPositive();
        int missing = chunks(id) - embedded(id);
        assertThat(jdbc.queryForObject("""
                SELECT sum(request_count)::int FROM model_batch WHERE book_id = ? AND status = 'SUBMITTED'""",
                Integer.class, id)).isEqualTo(1);

        turn();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
        // every text was asked for once, except the ones of the failed request: asked twice, the first time in vain
        assertThat(requestedTexts(id, "SUCCEEDED")).isEqualTo(chunks(id));
        assertThat(requestedTexts(id, "ERRORED")).isEqualTo(missing);
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isZero();
    }

    @Test
    void resultsAreMatchedByTheirKeyWhateverTheirOrder() throws Exception {
        UUID id = outlineBook(true);
        stub.reverseResults(true);

        turn();
        turn();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        List<UUID> ids = jdbc.queryForList("SELECT id FROM chunk WHERE book_id = ? ORDER BY ordinal", UUID.class, id);
        for (UUID chunk : ids) {
            String text = jdbc.queryForObject("SELECT text FROM chunk WHERE id = ?", String.class, chunk);
            float[] expected = embeddings.embed(EmbeddingGateway.Call.of(List.of(text.strip()),
                    EmbeddingGateway.Purpose.DOCUMENT, com.personallibrary.model.CallContext.of("test"))).vectors()
                    .get(0);
            String stored = jdbc.queryForObject("SELECT embedding::text FROM chunk_embedding WHERE chunk_id = ?",
                    String.class, chunk);
            assertThat(cosine(expected, parse(stored))).as("vector of chunk %s", chunk).isGreaterThan(0.999);
        }
    }

    @Test
    void expiredBatchesAreAskedAgainAndThenTheStageFinishesOnline() throws Exception {
        UUID id = outlineBook(true);
        stub.expireNextBatches(1000);

        for (int round = 0; round < 3; round++) {
            turn();
        }

        assertThat(stageStatus(id, "EMBED")).isEqualTo("DONE");
        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
        assertThat(jdbc.queryForObject("SELECT batch_rounds FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isEqualTo(3);
        assertThat(callRows(id, "EMBED_CHUNKS", "EMBEDDING", "SUCCEEDED")).isPositive();
        assertThat(callRows(id, "EMBED_CHUNKS", "BATCH", "SUCCEEDED")).isZero();
        assertThat(requestedTexts(id, "EXPIRED")).isEqualTo(3 * chunks(id));
    }

    @Test
    void aSubmitWhoseAnswerWasLostIsAdoptedAndNotPaidTwice() throws Exception {
        UUID id = outlineBook(true);
        stub.loseNextSubmits(1);

        engine.runUntilIdle(); // the vendor took the first batch, our side lost the answer

        assertThat(batchStatuses(id, "EMBED")).containsExactly("PREPARED");
        assertThat(stageSummary(id, "EMBED")).startsWith("Waiting:");
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ?", id);
        engine.runUntilIdle(); // the stage finds the unconfirmed batch and does not submit it again
        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        assertThat(batchStatuses(id, "EMBED")).containsExactly("PREPARED");

        batches.pollDue(); // reconciliation finds the vendor's batch by its marker
        assertThat(batchStatuses(id, "EMBED")).containsExactly("SUBMITTED");

        for (int i = 0; i < 6 && !"READY".equals(indexingStatus(id)); i++) {
            turn();
        }

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
        assertThat(requestedTexts(id, "SUCCEEDED")).isEqualTo(chunks(id)); // nothing was asked for twice
        assertThat(batchStatuses(id, "EMBED")).doesNotContain("LOST");
    }

    @Test
    void aSubmitTheVendorRefusedCostsAnAttemptAndIsTriedAgain() throws Exception {
        UUID id = outlineBook(true);
        stub.refuseNextSubmits(1);

        engine.runUntilIdle();

        assertThat(batchStatuses(id, "EMBED")).containsExactly("FAILED");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isEqualTo(1);
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ?", id);

        turn();
        turn();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
    }

    @Test
    void aBatchThatNeverReachedTheVendorBecomesLostAndItsStageRunsAgain() throws Exception {
        UUID book = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO model_batch (id, vendor, kind, model, book_id, stage, status, request_count, prepared_at)
                VALUES (?, 'stub', 'GENERATION', 'stub', ?, 'TOC_PARSE', 'PREPARED', 1, now() - interval '1 hour')""",
                batch, book);
        jdbc.update("INSERT INTO model_batch_item (batch_id, custom_id, seq, work_key) VALUES (?, 'x_0', 0, 'k')",
                batch);
        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isTrue();

        batches.pollDue();

        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM model_batch WHERE id = ?", String.class, batch))
                .isEqualTo("LOST");
        var settled = batches.settled(book, "TOC_PARSE");
        assertThat(settled).hasSize(1);
        assertThat(settled.get(0).items()).singleElement()
                .satisfies(i -> assertThat(i.status()).isEqualTo(BatchGateway.ItemStatus.ERRORED));
        assertThat(batches.withoutUnsettled(List.of(new BatchGateway.StageRef(book, "TOC_PARSE")))).hasSize(1);
    }

    @Test
    void aResultAppliedTwiceChangesNothing() throws Exception {
        UUID id = outlineBook(true);
        engine.runUntilIdle();
        batches.pollDue();
        List<BatchGateway.Item> items = batches.settled(id, "EMBED").stream().flatMap(s -> s.items().stream())
                .toList();
        assertThat(items).isNotEmpty();
        StageContext context = new DirectContext(bookId(id), jdbc);

        embedStage.applyBatchResults(context, items);
        int once = embedded(id);
        String vectors = jdbc.queryForObject("SELECT string_agg(embedding::text, '' ORDER BY chunk_id) "
                + "FROM chunk_embedding WHERE book_id = ?", String.class, id);
        embedStage.applyBatchResults(context, items);

        assertThat(once).isPositive();
        assertThat(embedded(id)).isEqualTo(once);
        assertThat(jdbc.queryForObject("SELECT string_agg(embedding::text, '' ORDER BY chunk_id) "
                + "FROM chunk_embedding WHERE book_id = ?", String.class, id)).isEqualTo(vectors);
    }

    @Test
    void switchingToSyncGivesUpTheBatchAndFinishesOnline() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("switch-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("AWAITING_BATCH");

        switchMode(id, "SYNC");

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("PENDING");
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("CANCELLED");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "CANCELLED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT indexing_mode FROM book WHERE id = ?", String.class, id))
                .isEqualTo("SYNC");

        engine.runUntilIdle();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(callRows(id, "TOC_PARSE", "ONLINE", "SUCCEEDED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM model_batch WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isZero();
    }

    @Test
    void switchingToSyncKeepsTheAnswersTheVendorAlreadyGave() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("keep-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.release(); // the vendor finished meanwhile; the poller has not looked yet

        switchMode(id, "SYNC");
        engine.runUntilIdle();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "SUCCEEDED")).isEqualTo(1);
        assertThat(callRows(id, "TOC_PARSE", "ONLINE", "SUCCEEDED")).isZero(); // nothing was paid for twice
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("COMPLETED");
    }

    @Test
    void switchingToBatchIndexesTheRemainingStagesWithBatches() throws Exception {
        UUID id = outlineBook(false);
        switchMode(id, "BATCH");

        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        turn();
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void theModeEndpointValidatesItsInput() throws Exception {
        UUID id = outlineBook(false);
        mvc.perform(post("/api/books/" + id + "/indexing").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INDEXING_MODE_REQUIRED"));
        mvc.perform(post("/api/books/" + UUID.randomUUID() + "/indexing").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"BATCH\"}")).andExpect(status().isNotFound());
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return dot / Math.sqrt(na * nb);
    }

    private static float[] parse(String vector) {
        String[] parts = vector.substring(1, vector.length() - 1).split(",");
        float[] result = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            result[i] = Float.parseFloat(parts[i]);
        }
        return result;
    }

    /** A context that writes straight through: for calling a stage's apply step outside the engine. */
    private record DirectContext(BookId bookId, JdbcTemplate jdbc) implements StageContext {
        @Override
        public IndexingMode mode() {
            return IndexingMode.BATCH;
        }

        @Override
        public int attempt() {
            return 1;
        }

        @Override
        public UUID traceId() {
            return UUID.randomUUID();
        }

        @Override
        public void checkActive() {
        }

        @Override
        public <T> T fenced(Function<JdbcTemplate, T> work) {
            return work.apply(jdbc);
        }

        @Override
        public StageOutcome complete(Function<JdbcTemplate, StageOutcome> work) {
            return work.apply(jdbc);
        }
    }
}
