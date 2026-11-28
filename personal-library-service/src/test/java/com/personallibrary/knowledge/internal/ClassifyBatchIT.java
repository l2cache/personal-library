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
}
