package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategoryService.CategoryNode;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The owner's categorisation of a book is authoritative: the moment the owner assigns a category the model's
 * assignments of the book are gone, the model assigns none while the owner has one, and it takes over again only when
 * the owner removed their last category. With only a top-level category from the owner it may suggest a subcategory
 * but never assigns it.
 */
class OwnerCategoryRulesIT extends AbstractClassifyIT {

    private CategoryNode computing;
    private CategoryNode software;
    private CategoryNode hardware;
    private CategoryNode cooking;

    private void taxonomy() {
        computing = categoryService.create("Computing", null);
        software = categoryService.create("Software engineering", computing.id());
        hardware = categoryService.create("Hardware", computing.id());
        cooking = categoryService.create("Cooking", null);
    }

    private List<String> categories(UUID book) throws Exception {
        JsonNode node = json.readTree(mvc.perform(get("/api/books/" + book + "/categories")).andReturn().getResponse()
                .getContentAsString());
        List<String> shown = new ArrayList<>();
        node.get("categories").forEach(c -> shown.add(c.get("name").asText() + " " + c.get("source").asText()));
        return shown;
    }

    private JsonNode suggestions(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/category-suggestions").param("bookId", book.toString()))
                .andReturn().getResponse().getContentAsString()).get("items");
    }

    @Test
    void whenTheOwnerAssignsACategoryTheModelsAssignmentsAreRemovedAtOnce() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        assertThat(categories(id)).containsExactly("Software engineering MODEL");

        mvc.perform(put("/api/books/" + id + "/categories/" + cooking.id())).andExpect(status().isOk());

        // in the owner's command, not at the next run
        assertThat(categories(id)).containsExactly("Cooking USER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_category WHERE book_id = ? AND source = 'MODEL'",
                Integer.class, id)).isZero();
    }

    @Test
    void aStaleModelCategoryDoesNotComeBackWhileTheOwnerHasOne() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        mvc.perform(put("/api/books/" + id + "/categories/" + cooking.id())).andExpect(status().isOk());

        reclassify(id);

        assertThat(categories(id)).containsExactly("Cooking USER");
        assertThat(decisionCalls(id, "organization/book-category")).as("no category decision for an owner's book")
                .isEqualTo(1); // the one of the first run
    }

    @Test
    void whenTheOwnerRemovesTheirLastCategoryTheModelMayAssignAgainOnTheNextRun() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        mvc.perform(put("/api/books/" + id + "/categories/" + cooking.id())).andExpect(status().isOk());
        mvc.perform(delete("/api/books/" + id + "/categories/" + cooking.id())).andExpect(status().isOk());
        assertThat(categories(id)).isEmpty();

        reclassify(id);

        assertThat(categories(id)).containsExactly("Software engineering MODEL");
    }

    @Test
    void withOnlyATopLevelCategoryFromTheOwnerTheModelSuggestsASubcategoryAndNeverAssignsIt() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = upload("Kotlin Domain Modeling", null);
        mvc.perform(put("/api/books/" + id + "/categories/" + computing.id())).andExpect(status().isOk());

        engine.runUntilIdle();

        assertThat(categories(id)).containsExactly("Computing USER");
        JsonNode open = suggestions(id);
        assertThat(open).hasSize(1);
        assertThat(open.get(0).get("parentName").asText()).isEqualTo("Computing");
        assertThat(open.get(0).get("name").asText()).isEqualTo("Software engineering");
        assertThat(decisionCalls(id, "organization/book-subcategory")).isEqualTo(1);
        assertThat(decisionCalls(id, "organization/book-category")).isZero();

        mvc.perform(post("/api/category-suggestions/" + open.get(0).get("id").asText() + "/accept"))
                .andExpect(status().isOk());
        assertThat(categories(id)).containsExactlyInAnyOrder("Computing USER", "Software engineering USER");
    }

    @Test
    void nothingIsSuggestedWhenTheOwnerChoseASubcategoryOrACategoryWithoutOne() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID chosenSub = upload("Kotlin Domain Modeling", null);
        mvc.perform(put("/api/books/" + chosenSub + "/categories/" + hardware.id())).andExpect(status().isOk());
        UUID leaf = upload("Another Kotlin Modeling", null);
        mvc.perform(put("/api/books/" + leaf + "/categories/" + cooking.id())).andExpect(status().isOk());

        engine.runUntilIdle();

        assertThat(suggestions(chosenSub)).isEmpty();
        assertThat(suggestions(leaf)).isEmpty();
        assertThat(categories(chosenSub)).containsExactly("Hardware USER");
        assertThat(decisionCalls(chosenSub, "organization/book-subcategory")).isZero();
    }
}
