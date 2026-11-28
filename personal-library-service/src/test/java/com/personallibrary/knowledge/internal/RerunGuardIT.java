package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * Re-classify is not a paid button without a guard: by default it reuses every answer whose inputs did not change; the
 * explicit "ask the models again" is refused while a run is on its way and for a cooldown, and the record of the last
 * finished run is kept until a new one finishes.
 */
class RerunGuardIT extends AbstractClassifyIT {

    private JsonNode state(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/classification")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    void reclassifyReusesTheStoredAnswersAndCostsNothingWhenNothingChanged() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");
        int requests = controls.proposeRequests.get() + controls.decisionRequests.get();
        int rows = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Integer.class, id);

        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/books/" + id + "/classification/rerun")).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.queued").value(true));
            engine.runUntilIdle();
        }

        assertThat(controls.proposeRequests.get() + controls.decisionRequests.get()).as("five re-runs, no model call")
                .isEqualTo(requests);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Integer.class, id))
                .isEqualTo(rows);
        assertThat(tags(id)).containsEntry("Kotlin", "MODEL");
    }

    @Test
    void reclassifyAsksAgainOnlyWhatItsInputsChanged() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        int proposals = controls.proposeRequests.get();
        // the owner gives the book a tag: the profile the models are shown changes, so they are asked again
        mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"DSL\"}")).andExpect(status().isOk());

        mvc.perform(post("/api/books/" + id + "/classification/rerun")).andExpect(status().isAccepted());
        engine.runUntilIdle();

        assertThat(controls.proposeRequests.get()).isEqualTo(proposals + 1);
    }

    @Test
    void askingTheModelsAgainForgetsTheAnswersButKeepsTheLastReportAndIsGuarded() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");
        int proposals = controls.proposeRequests.get();
        assertThat(state(id).get("report").isNull()).isFalse();
        assertThat(state(id).get("running").asBoolean()).isFalse();

        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.queued").value(true));

        // queued: the record of the last finished run is still there, marked as a run that is about to change
        JsonNode queued = state(id);
        assertThat(queued.get("report").isNull()).isFalse();
        assertThat(queued.get("completedAt").isNull()).isFalse();
        assertThat(queued.get("running").asBoolean()).isTrue();
        // and a second request is refused while the first is on its way
        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CLASSIFICATION_BUSY"));

        engine.runUntilIdle();

        assertThat(controls.proposeRequests.get()).as("the models were asked again").isEqualTo(proposals + 1);
        assertThat(state(id).get("running").asBoolean()).isFalse();
        // within the cooldown it is refused, with the time it is allowed again
        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("CLASSIFICATION_COOLDOWN"));
        assertThat(state(id).get("nextForceAt").isNull()).isFalse();
        assertThat(controls.proposeRequests.get()).isEqualTo(proposals + 1);

        // after the cooldown it is allowed again
        jdbc.update("UPDATE stage_model_result SET created_at = now() - interval '11 minutes' WHERE book_id = ? "
                + "AND stage = 'CLASSIFY' AND purpose = 'FORCED'", id);
        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isAccepted());
        engine.runUntilIdle();
        assertThat(controls.proposeRequests.get()).isEqualTo(proposals + 2);
    }

    @Test
    void theReportOfALastRunSurvivesARunThatFails() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        controls.failPropose = true;
        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isAccepted());

        engine.runUntilIdle(); // the vendor is down: the stage waits

        assertThat(state(id).get("report").isNull()).as("the last finished run is still shown").isFalse();
        assertThat(state(id).get("running").asBoolean()).isTrue();
    }
}
