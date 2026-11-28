package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** What the deploy of the stage does to books indexed before it, and how model tags meet smart collections. */
class ClassifyDeployAndCollectionsIT extends AbstractClassifyIT {

    private List<Map<String, Object>> otherStages(UUID id) {
        return jdbc.queryForList("""
                SELECT stage, status, stage_version, attempts, started_at, finished_at FROM processing_job
                WHERE book_id = ? AND stage <> 'CLASSIFY' ORDER BY stage""", id);
    }

    private int callsOutsideClassify(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND (prompt_id IS NULL "
                + "OR prompt_id NOT LIKE 'organization/%')", Integer.class, id);
    }

    @Test
    void aBookIndexedBeforeTheStageGetsOnlyTheNewStageAndNothingElseRunsAgain() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");
        // the state of a book of the owner indexed before this step: every stage done, no CLASSIFY job, no model tags
        jdbc.update("DELETE FROM processing_job WHERE book_id = ? AND stage = 'CLASSIFY'", id);
        jdbc.update("DELETE FROM book_tag WHERE book_id = ? AND source = 'MODEL'", id);
        jdbc.update("DELETE FROM stage_model_result WHERE book_id = ?", id);
        List<Map<String, Object>> stages = otherStages(id);
        int outside = callsOutsideClassify(id);
        controls.proposeRequests.set(0);

        engine.enqueue(new BookId(id), IndexingMode.SYNC); // what the starter does for every book at start-up
        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(otherStages(id)).as("no other stage ran again").isEqualTo(stages);
        assertThat(callsOutsideClassify(id)).as("no other model call").isEqualTo(outside);
        assertThat(controls.proposeRequests.get()).as("one proposal request for the book").isEqualTo(1);
        assertThat(tags(id)).containsEntry("DSL", "USER").containsEntry("Kotlin", "MODEL");
        assertThat(indexingStatus(id)).isEqualTo("READY");
        // a second start-up changes nothing
        engine.enqueue(new BookId(id), IndexingMode.SYNC);
        engine.runUntilIdle();
        assertThat(otherStages(id)).isEqualTo(stages);
        assertThat(controls.proposeRequests.get()).isEqualTo(1);
    }

    private JsonNode collection(String id) throws Exception {
        return json.readTree(mvc.perform(get("/api/collections/" + id)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
    }

    @Test
    void aSmartCollectionOnAModelTagFollowsTheClassificationAndNeedsAttentionWhenTheTagIsDeleted() throws Exception {
        controls.labels = List.of("Zymurgy");
        controls.applies.put("zymurgy", 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        UUID zymurgy = UUID.fromString(json.readTree(mvc.perform(get("/api/tags").param("q", "Zymurgy")).andReturn()
                .getResponse().getContentAsString()).get("items").get(0).get("id").asText());
        String body = "{\"name\":\"Zymurgy shelf " + System.nanoTime() + "\",\"kind\":\"SMART\",\"criteria\":"
                + "{\"tagIds\":[\"" + zymurgy + "\"]}}";
        String collection = json.readTree(mvc.perform(post("/api/collections").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .get("id").asText();
        assertThat(collection(collection).get("bookCount").asLong()).isEqualTo(1);
        assertThat(collection(collection).get("state").asText()).isEqualTo("OK");

        // the owner removes the model tag from the book: the book leaves the collection, the collection stays healthy
        mvc.perform(delete("/api/books/" + id + "/tags/" + zymurgy)).andExpect(status().isOk());
        assertThat(collection(collection).get("bookCount").asLong()).isZero();
        assertThat(collection(collection).get("state").asText()).isEqualTo("OK");

        // the owner restores it and deletes the tag from the vocabulary: the criterion is gone, so it needs attention
        mvc.perform(post("/api/books/" + id + "/tags/" + zymurgy + "/restore")).andExpect(status().isOk());
        assertThat(collection(collection).get("bookCount").asLong()).isEqualTo(1);
        mvc.perform(delete("/api/tags/" + zymurgy)).andExpect(status().isNoContent());
        JsonNode view = collection(collection);
        assertThat(view.get("state").asText()).isEqualTo("NEEDS_ATTENTION");
        assertThat(view.get("bookCount").asLong()).isZero();
        assertThat(view.get("dangling").get("tagIds").get(0).asText()).isEqualTo(zymurgy.toString());
    }
}
