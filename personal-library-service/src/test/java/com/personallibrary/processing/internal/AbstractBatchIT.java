package com.personallibrary.processing.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.StubBatchControl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/**
 * Base of the batch indexing tests. The application runs without the engine's and the poller's threads: a test runs
 * the engine ({@code runUntilIdle}) and then lets the poller ask the stub vendor ({@code batches.pollDue()}), which is
 * exactly the alternation of a real run, with the waiting taken out.
 */
abstract class AbstractBatchIT extends AbstractSectionIT {

    @Autowired
    BatchGateway batches;
    @Autowired
    StubBatchControl stub;

    // The failures armed in the stub are global to the context (a vendor batch does not say whose it is). They are safe
    // because AbstractPipelineIT empties the library before every test: the only books are the test's own.

    @AfterEach
    void resetStubBatch() {
        stub.reset();
    }

    UUID uploadBatch(byte[] pdf) throws Exception {
        return upload(pdf, "\"indexingMode\":\"BATCH\"");
    }

    /** One turn of the real loop: the engine runs what is due, the poller follows the batches, the engine wakes up. */
    void turn() {
        engine.runUntilIdle();
        batches.pollDue();
        engine.runUntilIdle();
    }

    void switchMode(UUID book, String mode) throws Exception {
        mvc.perform(post("/api/books/" + book + "/indexing").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"" + mode + "\"}")).andExpect(status().isOk());
    }

    List<String> batchStatuses(UUID book, String stage) {
        return jdbc.queryForList("SELECT status FROM model_batch WHERE book_id = ? AND stage = ? ORDER BY prepared_at",
                String.class, book, stage);
    }

    int callRows(UUID book, String purpose, String mode, String status) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = ? AND mode = ? AND status = ?""",
                Integer.class, book, purpose, mode, status);
    }
}
