package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** A book skipped as "not enough to classify" is queued again when the owner gives it something to go by. */
class SkippedRequeueIT extends AbstractClassifyIT {

    private UUID skippedBook() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        jdbc.update("UPDATE processing_job SET status = 'SKIPPED', summary = 'Not enough to classify' WHERE book_id = ?"
                + " AND stage = 'CLASSIFY'", id);
        jdbc.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = 'CLASSIFY'", id);
        return id;
    }

    @Test
    void anOwnerTagQueuesTheSkippedBookAgain() throws Exception {
        UUID id = skippedBook();
        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("SKIPPED");

        mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"DSL\"}")).andExpect(status().isOk());
        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("PENDING");
        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).containsEntry("Kotlin", "MODEL");
    }

    @Test
    void aClassifiedBookIsNeverQueuedByItself() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        int proposals = controls.proposeRequests.get();

        mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"DSL\"}")).andExpect(status().isOk());
        engine.runUntilIdle();

        assertThat(controls.proposeRequests.get()).isEqualTo(proposals);
        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
    }
}
