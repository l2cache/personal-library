package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
        List<Integer> sizes = jdbc.queryForList("SELECT request_count FROM model_batch WHERE book_id = ? AND stage = 'EMBED'",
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

    /** Gets an embedding stage into the owner-decision state: every batch expires, three rounds are used up. */
    private UUID incompleteBook() throws Exception {
        UUID id = outlineBook(true);
        stub.expireNextBatches(1000);
        for (int round = 0; round < 4; round++) {
            turn();
        }
        return id;
    }

    @Test
    void batchesThatKeepExpiringStopTheStageForTheOwnersDecisionInsteadOfPayingOnline() throws Exception {
        UUID id = incompleteBook();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("BATCH_INCOMPLETE");
        assertThat(indexingStatus(id)).isEqualTo("BATCH_INCOMPLETE");
        assertThat(stageSummary(id, "EMBED")).startsWith("Batch indexing could not finish: ")
                .contains("3 rounds of batches").endsWith(", 0 of " + jdbc.queryForObject("""
                        SELECT count(DISTINCT i.work_key) FROM model_batch_item i JOIN model_batch b ON b.id = i.batch_id
                        WHERE b.book_id = ? AND b.stage = 'EMBED'""", Integer.class, id) + " requests done");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isZero();
        assertThat(embedded(id)).isZero();
        assertThat(callRows(id, "EMBED_CHUNKS", "EMBEDDING", "SUCCEEDED")).isZero(); // nothing paid online
        int batchesBefore = batchStatuses(id, "EMBED").size();

        turn(); // the loop leaves the stage alone: it needs the owner
        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("BATCH_INCOMPLETE");
        assertThat(batchStatuses(id, "EMBED")).hasSize(batchesBefore);
        mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("BATCH_INCOMPLETE"))
                .andExpect(jsonPath("$.stages[?(@.stage=='EMBED')].batch.requests").isNotEmpty())
                .andExpect(jsonPath("$.stages[?(@.stage=='EMBED')].batch.done").value(0));
    }

    @Test
    void theOwnerCanTryTheBatchAgain() throws Exception {
        UUID id = incompleteBook();
        stub.expireNextBatches(0);

        mvc.perform(post("/api/books/" + id + "/processing/retry")).andExpect(status().isOk());
        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");
        for (int i = 0; i < 6 && !"READY".equals(indexingStatus(id)); i++) {
            turn();
        }

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
        assertThat(callRows(id, "EMBED_CHUNKS", "EMBEDDING", "SUCCEEDED")).isZero();
        assertThat(callRows(id, "EMBED_CHUNKS", "BATCH", "SUCCEEDED")).isPositive();
        assertThat(jdbc.queryForObject("SELECT batch_rounds FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isLessThanOrEqualTo(1);
    }

    @Test
    void theOwnerCanFinishWithSynchronousIndexing() throws Exception {
        UUID id = incompleteBook();

        switchMode(id, "SYNC");
        assertThat(stageStatus(id, "EMBED")).isEqualTo("PENDING");
        engine.runUntilIdle();

        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(embedded(id)).isEqualTo(chunks(id));
        assertThat(callRows(id, "EMBED_CHUNKS", "EMBEDDING", "SUCCEEDED")).isPositive();
        assertThat(jdbc.queryForObject("SELECT indexing_mode FROM book WHERE id = ?", String.class, id))
                .isEqualTo("SYNC");
    }

    @Test
    void aBatchTheVendorRefusesStopsTheStageAtOnceForTheOwnersDecision() throws Exception {
        UUID id = outlineBook(true);
        stub.refuseNextSubmits(1);

        engine.runUntilIdle();

        assertThat(batchStatuses(id, "EMBED")).containsExactly("FAILED");
        assertThat(stageStatus(id, "EMBED")).isEqualTo("BATCH_INCOMPLETE");
        assertThat(stageSummary(id, "EMBED")).startsWith("Batch indexing could not finish: ")
                .contains("refuses this batch");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                Integer.class, id)).isZero();
        assertThat(callRows(id, "EMBED_CHUNKS", "EMBEDDING", "SUCCEEDED")).isZero();
        switchMode(id, "SYNC");
        engine.runUntilIdle();
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void theCardSaysWhenTheBatchWasSubmittedAndHowFarItIs() throws Exception {
        UUID id = outlineBook(true);
        stub.hold();

        engine.runUntilIdle();

        assertThat(stageStatus(id, "EMBED")).isEqualTo("AWAITING_BATCH");
        assertThat(jdbc.queryForObject("SELECT batch_requests FROM book_card WHERE book_id = ?", Integer.class, id))
                .isPositive();
        assertThat(jdbc.queryForObject("SELECT batch_submitted_at IS NOT NULL FROM book_card WHERE book_id = ?",
                Boolean.class, id)).isTrue();
        mvc.perform(get("/api/books?limit=200")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + id + "')].batch.requests").isNotEmpty())
                .andExpect(jsonPath("$.items[?(@.id=='" + id + "')].batch.submittedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[?(@.id=='" + id + "')].indexingStatus").value("AWAITING_BATCH"));

        stub.release();
        for (int i = 0; i < 6 && !"READY".equals(indexingStatus(id)); i++) {
            turn();
        }

        assertThat(jdbc.queryForObject("SELECT batch_requests FROM book_card WHERE book_id = ?", Integer.class, id))
                .isNull();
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
    void aBatchThatNeverReachedTheVendorBecomesLostAndItsStageRunsAgain() throws Exception {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(jdbc);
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
    void aCancelThatFailsIsRetriedUntilTheVendorConfirmsTheEnd() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("cancel-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.failNextCancels(1);

        switchMode(id, "SYNC");

        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("CANCEL_PENDING");
        assertThat(stub.cancelledBatches()).isEmpty(); // the vendor never got the cancel: it keeps running and billing
        assertThat(batches.hasUnsettled(id, "TOC_PARSE")).isFalse(); // the stage does not wait for it

        batches.pollDue(); // the poller asks again

        assertThat(stub.cancelledBatches()).hasSize(1);
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("CANCELLED");
    }

    @Test
    void aBatchThatCompletesWhileItsCancelIsPendingKeepsItsResults() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("late-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.failNextCancels(1);
        switchMode(id, "SYNC");
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("CANCEL_PENDING");

        stub.release(); // the vendor finished the work after all
        batches.pollDue();

        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("COMPLETED");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "SUCCEEDED")).isEqualTo(1);
        var settled = batches.settled(id, "TOC_PARSE");
        assertThat(settled).hasSize(1);
        assertThat(settled.get(0).items()).allMatch(BatchGateway.Item::answered); // reusable, not paid twice
    }

    @Test
    void cancellingASubmitThatWasNeverConfirmedFindsOurBatchAtTheVendorAndNeverSomeoneElses() throws Exception {
        UUID id = outlineBook(true);
        stub.hold().anonymousCandidates(true).loseNextSubmits(1).addForeignBatch(7);
        engine.runUntilIdle(); // the vendor took the batch, our side lost the answer
        assertThat(batchStatuses(id, "EMBED")).containsExactly("PREPARED");

        switchMode(id, "SYNC");

        // the vendor batch of ours was found (same number of requests, created after ours) and cancelled
        assertThat(stub.cancelledBatches()).hasSize(1).noneMatch(c -> c.contains("foreign"));
        assertThat(batchStatuses(id, "EMBED")).containsExactly("CANCEL_PENDING");
        batches.pollDue();
        assertThat(batchStatuses(id, "EMBED")).containsExactly("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT vendor_batch_id FROM model_batch WHERE book_id = ?", String.class, id))
                .startsWith("stubbatch_").doesNotContain("foreign");
    }

    @Test
    void aSuspensionThatLostItsLeaseLeavesTheBatchToTheNewOwner() throws Exception {
        UUID id = outlineBook(true);
        stub.hold().onSubmit(() -> jdbc.update("""
                UPDATE processing_job SET claims = claims + 1, lease_owner = 'other-worker'
                WHERE book_id = ? AND stage = 'EMBED'""", id));

        engine.runUntilIdle();

        // the execution lost its job meanwhile; the batch it submitted is not cancelled under the new owner
        assertThat(batchStatuses(id, "EMBED")).isNotEmpty().containsOnly("SUBMITTED");
        assertThat(stub.cancelledBatches()).isEmpty();
        jdbc.update("UPDATE processing_job SET status = 'FAILED', lease_owner = NULL, lease_until = NULL WHERE book_id = ?", id);
    }

    @Test
    void aBatchWhoseVendorHasNoClientAnyMoreIsReportedAndExpires() throws Exception {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(jdbc);
        UUID batch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO model_batch (id, vendor, kind, model, book_id, stage, status, vendor_batch_id, request_count,
                    submitted_at, expires_at)
                VALUES (?, 'nonesuch', 'GENERATION', 'x', ?, 'TOC_PARSE', 'SUBMITTED', 'vb_1', 1, now(),
                        now() + interval '1 hour')""", batch, book);
        jdbc.update("INSERT INTO model_batch_item (batch_id, custom_id, seq, work_key) VALUES (?, 'x_0', 0, 'k')", batch);

        batches.pollDue();

        assertThat(batches.progress(book, "TOC_PARSE")).get().extracting(BatchGateway.Progress::detail)
                .asString().isEqualTo("The key for nonesuch is missing \u2014 batch vb_1 cannot be collected");
        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isTrue();

        jdbc.update("UPDATE model_batch SET expires_at = now() - interval '3 hours', next_poll_at = now() WHERE id = ?",
                batch);
        batches.pollDue(); // past its expiry (and the grace): the requests count as expired, the stage may go on

        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM model_batch WHERE id = ?", String.class, batch))
                .isEqualTo("COMPLETED");
    }

    @Test
    void aBatchWhoseStatusChecksKeepFailingIsAskedAgainWithBackoffShownToTheOwnerAndExpiresInTheEnd() throws Exception {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(jdbc);
        UUID batch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO model_batch (id, vendor, kind, model, book_id, stage, status, vendor_batch_id, request_count,
                    submitted_at, expires_at)
                VALUES (?, 'stub', 'GENERATION', 'x', ?, 'TOC_PARSE', 'SUBMITTED', 'vb_poll', 1, now(),
                        now() + interval '1 hour')""", batch, book);
        jdbc.update("INSERT INTO model_batch_item (batch_id, custom_id, seq, work_key) VALUES (?, 'x_0', 0, 'k')", batch);
        stub.failNextPolls(100);

        // 25 failing polls (more than the 20 of the live run): the batch stays unsettled, is asked again every time and
        // the error is on the progress the processing card shows
        long lastGap = 0;
        for (int i = 1; i <= 25; i++) {
            jdbc.update("UPDATE model_batch SET next_poll_at = now() WHERE id = ?", batch);
            batches.pollDue();
            assertThat(jdbc.queryForObject("SELECT poll_count FROM model_batch WHERE id = ?", Integer.class, batch))
                    .isEqualTo(i);
            long gap = jdbc.queryForObject(
                    "SELECT extract(epoch FROM next_poll_at - last_polled_at)::bigint FROM model_batch WHERE id = ?",
                    Long.class, batch);
            assertThat(gap).isGreaterThanOrEqualTo(lastGap).isLessThanOrEqualTo(600); // never shrinks, bounded
            lastGap = gap;
        }
        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isTrue();
        assertThat(batches.progress(book, "TOC_PARSE")).get().extracting(BatchGateway.Progress::detail).asString()
                .isEqualTo("The last status check failed: MODEL_REQUEST_REJECTED: stub answered HTTP 307");

        // past the vendor's expiry and the grace it is not asked for ever: the requests count as expired
        jdbc.update("UPDATE model_batch SET expires_at = now() - interval '3 hours', next_poll_at = now() WHERE id = ?",
                batch);
        batches.pollDue();

        assertThat(batches.hasUnsettled(book, "TOC_PARSE")).isFalse();
        assertThat(jdbc.queryForMap("SELECT status, error FROM model_batch WHERE id = ?", batch))
                .containsEntry("status", "COMPLETED");
        assertThat(jdbc.queryForObject("SELECT error FROM model_batch_item WHERE batch_id = ?", String.class, batch))
                .contains("could not be followed before it expired").contains("HTTP 307");
    }

    @Test
    void aBatchTheVendorEndedIsNeverSettledAsExpiredWhileItsResultsCannotBeCollected() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("dl-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("SUBMITTED");
        stub.release();
        stub.failNextResults(1000);

        // the vendor reports the batch ended, the download fails every time: retried with backoff and shown to the owner
        for (int i = 0; i < 6; i++) {
            jdbc.update("UPDATE model_batch SET next_poll_at = now() WHERE book_id = ?", id);
            batches.pollDue();
        }
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("SUBMITTED");
        assertThat(batches.hasUnsettled(id, "TOC_PARSE")).isTrue();
        assertThat(batches.progress(id, "TOC_PARSE")).get().extracting(BatchGateway.Progress::detail).asString()
                .startsWith("The results of the finished batch could not be collected, trying again: ")
                .contains("MODEL_CALL_FAILED");

        // even past the expiry and the grace: the results exist and are paid for, so it is not thrown away
        jdbc.update("UPDATE model_batch SET expires_at = now() - interval '3 hours', next_poll_at = now() WHERE book_id = ?",
                id);
        batches.pollDue();
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("SUBMITTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM model_batch_item i JOIN model_batch b ON b.id = i.batch_id"
                + " WHERE b.book_id = ? AND i.status = 'ERROR'", Integer.class, id)).isZero();

        // the download works again: the results are applied
        stub.failNextResults(0);
        jdbc.update("UPDATE model_batch SET next_poll_at = now() WHERE book_id = ?", id);
        batches.pollDue();
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("COMPLETED");
        assertThat(callRows(id, "TOC_PARSE", "BATCH", "SUCCEEDED")).isEqualTo(1);
    }

    @Test
    void aBatchWhoseResultsStayUnreadableForDaysAfterItsExpiryFailsWithTheLastError() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("giveup-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.release();
        stub.failNextResults(1000);

        jdbc.update("UPDATE model_batch SET expires_at = now() - interval '4 days', next_poll_at = now() WHERE book_id = ?",
                id);
        batches.pollDue();

        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("FAILED");
        assertThat(batches.hasUnsettled(id, "TOC_PARSE")).isFalse();
        assertThat(jdbc.queryForObject("SELECT i.error FROM model_batch_item i JOIN model_batch b ON b.id = i.batch_id"
                + " WHERE b.book_id = ?", String.class, id)).contains("ended the batch but its results could not be read for 3 days")
                .contains("MODEL_CALL_FAILED").contains("stub results download failed");
    }

    @Test
    void aResultsFileTooLargeToReadFailsTheBatchAtOnceWithAMessageForTheOwner() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("big-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.release();
        stub.oversizeNextResults(1000);

        jdbc.update("UPDATE model_batch SET next_poll_at = now() WHERE book_id = ?", id);
        batches.pollDue();

        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("FAILED"); // not retried for days
        assertThat(jdbc.queryForObject("SELECT i.error FROM model_batch_item i JOIN model_batch b ON b.id = i.batch_id"
                + " WHERE b.book_id = ?", String.class, id)).contains("larger than this application reads")
                .contains("max-result-mb");
    }

    @Test
    void aBatchWithoutAnExpiryGivesUpDaysAfterItsSubmitPlusADay() throws Exception {
        UUID id = uploadBatch(TocBooks.contentsAtBack("noexp-" + System.nanoTime(), true));
        stub.hold();
        engine.runUntilIdle();
        stub.release();
        stub.failNextResults(1000);

        jdbc.update("UPDATE model_batch SET expires_at = NULL, submitted_at = now() - interval '2 days',"
                + " next_poll_at = now() WHERE book_id = ?", id);
        batches.pollDue();
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("SUBMITTED"); // 24 h + 3 d not yet past

        jdbc.update("UPDATE model_batch SET submitted_at = now() - interval '5 days', next_poll_at = now() WHERE book_id = ?",
                id);
        batches.pollDue();
        assertThat(batchStatuses(id, "TOC_PARSE")).containsExactly("FAILED");
    }

    @Test
    void theModeChangeIsVisibleToClientsHoldingAnETag() throws Exception {
        UUID id = outlineBook(false);
        String before = mvc.perform(get("/api/books/" + id)).andReturn().getResponse().getHeader("ETag");

        switchMode(id, "BATCH");
        String after = mvc.perform(get("/api/books/" + id)).andReturn().getResponse().getHeader("ETag");

        assertThat(before).isNotNull().isNotEqualTo(after);
    }

    @Test
    void theModeEndpointValidatesItsInput() throws Exception {
        UUID id = outlineBook(false);
        mvc.perform(post("/api/books/" + id + "/indexing").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INDEXING_MODE_REQUIRED"));
        mvc.perform(post("/api/books/" + id + "/indexing").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"WEEKLY\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INDEXING_MODE_INVALID"));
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
