package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategoryService.CategoryNode;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * A model call takes minutes, so what the owner did to the book since the stage read it is read again inside the
 * write, under the book's lock. {@code duringDecision} is the owner acting while the first decision is being made.
 */
class ClassifyAtomicityIT extends AbstractClassifyIT {

    private JsonNode categoriesOf(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/categories")).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void anOwnerCategoryAssignedWhileTheModelsAreAskedWinsAndNoModelCategoryIsWritten() throws Exception {
        CategoryNode computing = categoryService.create("Computing", null);
        categoryService.create("Software engineering", computing.id());
        CategoryNode cooking = categoryService.create("Cooking", null);
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = upload("Kotlin Domain Modeling", null);
        controls.duringDecision = () -> {
            try {
                mvc.perform(put("/api/books/" + id + "/categories/" + cooking.id())).andExpect(status().isOk());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        JsonNode categories = categoriesOf(id).get("categories");
        assertThat(categories).hasSize(1);
        assertThat(categories.get(0).get("name").asText()).isEqualTo("Cooking");
        assertThat(categories.get(0).get("source").asText()).isEqualTo("USER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_category WHERE book_id = ? AND source = 'MODEL'",
                Integer.class, id)).isZero();
        // and the shelf suggestion of a run that did not know is not left behind
        assertThat(jdbc.queryForObject("SELECT count(*) FROM category_suggestion WHERE book_id = ? AND status = 'OPEN'",
                Integer.class, id)).isZero();
    }

    @Test
    void aModelTagTheOwnerRemovedWhileTheModelsAreAskedIsNotAssignedAgain() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        UUID kotlin = UUID.fromString(tag(id, "Kotlin").get("id").asText());
        controls.duringDecision = () -> {
            try {
                mvc.perform(delete("/api/books/" + id + "/tags/" + kotlin)).andExpect(status().isOk());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        // the answer about the tags is asked again, and the owner removes the tag meanwhile
        jdbc.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = 'CLASSIFY' AND purpose = 'APPLIES'",
                id);
        runAgain(id);

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).doesNotContainKey("Kotlin");
        assertThat(rejectedTags(id)).contains("Kotlin");
    }

    @Test
    void aTagTheOwnerAddsWhileTheModelsAreAskedStaysTheirsAndFillsTheirRoom() throws Exception {
        UUID id = upload("Kotlin Domain Modeling", null);
        controls.duringDecision = () -> {
            try {
                mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Kotlin\"}")).andExpect(status().isOk());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).containsEntry("Kotlin", "USER");
        assertThat(jdbc.queryForList("SELECT source FROM book_tag bt JOIN tag t ON t.id = bt.tag_id WHERE bt.book_id = ?"
                + " AND t.normalized_name = 'kotlin' ORDER BY source", String.class, id)).contains("USER");
    }

    @Test
    void theRoomNextToTheOwnersTagsIsDecidedInsideTheWrite() throws Exception {
        controls.labels = List.of("Alpha", "Beta", "Gamma");
        for (String name : List.of("Alpha", "Beta", "Gamma")) {
            controls.applies.put(name.toLowerCase(), 0.95);
        }
        UUID id = upload("Kotlin Domain Modeling", null);
        // the owner fills the book to its limit of tags while the models are asked
        controls.duringDecision = () -> {
            try {
                for (int i = 0; i < com.personallibrary.organization.BookTagging.TAGS_MAX - 1; i++) {
                    mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"owner tag " + i + "\"}")).andExpect(status().isOk());
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).hasSize(com.personallibrary.organization.BookTagging.TAGS_MAX);
        assertThat(tags(id).values().stream().filter("MODEL"::equals).count()).isEqualTo(1);
    }
}
