package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

/** A book indexed in BATCH mode: the proposal goes through the vendor batch, the decisions stay online. */
class ClassifyBatchIT extends AbstractClassifyIT {

    @Test
    void theProposalIsBatchedAndTheDecisionsAreOnline() throws Exception {
        UUID id = upload("Kotlin Domain Modeling", "BATCH", "DSL");

        for (int i = 0; i < 6 && !"DONE".equals(stageStatus(id, "CLASSIFY")); i++) {
            turn();
        }

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(calls(id, "CLASSIFY_PROPOSE", "BATCH")).isEqualTo(1);
        assertThat(calls(id, "CLASSIFY_PROPOSE", "ONLINE")).as("no online call for batchable work").isZero();
        assertThat(controls.proposeRequests.get()).isEqualTo(1);
        assertThat(decisionCalls(id, "organization/book-tags")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND role = 'classification' "
                + "AND mode = 'BATCH'", Integer.class, id)).isZero();
        assertThat(tags(id)).containsEntry("DSL", "USER").containsEntry("Kotlin", "MODEL");
        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void anIncompleteEmbeddingBatchDoesNotStallTheClassificationAndNoNewVendorBatchStartsBehindTheOwnersBack()
            throws Exception {
        stubBatch.expireNextBatches(1000);
        UUID id = upload("Kotlin Domain Modeling", "BATCH", "DSL");

        for (int i = 0; i < 4; i++) {
            turn();
        }

        assertThat(stageStatus(id, "EMBED")).isEqualTo("BATCH_INCOMPLETE");
        // the classification was released: it ran up to the point where it needs a vendor batch and waits visibly
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = "
                + "'CLASSIFY_PROPOSE' AND mode = 'BATCH'", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT coalesce(max(summary), '') FROM processing_job WHERE book_id = ? AND "
                + "stage = 'CLASSIFY'", String.class, id)).contains("your decision");
        assertThat(stageStatus(id, "CLASSIFY")).isNotEqualTo("DONE");
        stubBatch.reset();
    }
}
