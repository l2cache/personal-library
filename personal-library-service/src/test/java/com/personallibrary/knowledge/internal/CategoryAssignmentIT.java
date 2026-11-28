package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategoryService.CategoryNode;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The category half of the classification: the owner's taxonomy, "none fits", suggestions and the owner's rights. */
class CategoryAssignmentIT extends AbstractClassifyIT {

    private CategoryNode computing;
    private CategoryNode software;

    private void taxonomy() {
        computing = categoryService.create("Computing", null);
        software = categoryService.create("Software engineering", computing.id());
        categoryService.create("Hardware", computing.id());
        categoryService.create("Cooking", null);
    }

    private JsonNode categoriesOf(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/categories")).andReturn().getResponse()
                .getContentAsString());
    }

    private JsonNode suggestions(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/category-suggestions").param("bookId", book.toString()))
                .andReturn().getResponse().getContentAsString()).get("items");
    }

    @Test
    void theBookGoesToTheExistingSubcategoryTheDecisionChooses() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        JsonNode categories = categoriesOf(id).get("categories");
        assertThat(categories).hasSize(1);
        assertThat(categories.get(0).get("id").asText()).isEqualTo(software.id().toString());
        assertThat(categories.get(0).get("source").asText()).isEqualTo("MODEL");
        assertThat(categories.get(0).get("confidence").asDouble()).isEqualTo(0.9);
        UUID call = UUID.fromString(categories.get(0).get("llmCallId").asText());
        assertThat(jdbc.queryForObject("SELECT prompt_id FROM llm_call WHERE id = ?", String.class, call))
                .isEqualTo("organization/book-subcategory");
        // the category decision, then the subcategory decision among the subcategories of the chosen category
        assertThat(decisionCalls(id, "organization/book-category")).isEqualTo(1);
        assertThat(decisionCalls(id, "organization/book-subcategory")).isEqualTo(1);
        // the proposed shelf exists: nothing to suggest
        assertThat(suggestions(id)).isEmpty();
        // the card is found by the subcategory and by its category
        mvc.perform(get("/api/books").param("categoryIds", computing.id().toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(id.toString()));
    }

    @Test
    void aCategoryWithoutSubcategoriesIsAssignedItself() throws Exception {
        taxonomy();
        controls.category = "Cooking";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(categoriesOf(id).get("categories").get(0).get("name").asText()).isEqualTo("Cooking");
        assertThat(decisionCalls(id, "organization/book-subcategory")).isZero();
    }

    @Test
    void noFittingCategoryBecomesASuggestionTheOwnerAccepts() throws Exception {
        taxonomy();
        controls.category = "NONE_OF_THESE";
        controls.categoryPath = List.of("Gardening", "Herbs");
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(categoriesOf(id).get("categories")).isEmpty();
        JsonNode suggestions = suggestions(id);
        assertThat(suggestions).hasSize(1);
        assertThat(suggestions.get(0).get("parentName").asText()).isEqualTo("Gardening");
        assertThat(suggestions.get(0).get("name").asText()).isEqualTo("Herbs");
        assertThat(suggestions.get(0).get("status").asText()).isEqualTo("OPEN");
        assertThat(categoryService.tree().stream().map(CategoryNode::name)).doesNotContain("Gardening");

        String suggestion = suggestions.get(0).get("id").asText();
        mvc.perform(post("/api/category-suggestions/" + suggestion + "/accept")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        CategoryNode gardening = categoryService.tree().stream().filter(c -> c.name().equals("Gardening")).findFirst()
                .orElseThrow();
        assertThat(gardening.children()).extracting(CategoryNode::name).containsExactly("Herbs");
        JsonNode categories = categoriesOf(id).get("categories");
        assertThat(categories.get(0).get("name").asText()).isEqualTo("Herbs");
        assertThat(categories.get(0).get("source").asText()).isEqualTo("USER"); // the owner decided
        mvc.perform(post("/api/category-suggestions/" + suggestion + "/accept")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_SUGGESTION_RESOLVED"));
    }

    @Test
    void aDismissedSuggestionIsNotProposedAgain() throws Exception {
        controls.categoryPath = List.of("Gardening");
        UUID id = uploadAndClassify("Kotlin Domain Modeling"); // no taxonomy yet: the shelf is suggested
        JsonNode suggestions = suggestions(id);
        assertThat(suggestions).hasSize(1);
        assertThat(suggestions.get(0).get("parentName").isNull()).isTrue();
        mvc.perform(post("/api/category-suggestions/" + suggestions.get(0).get("id").asText() + "/dismiss"))
                .andExpect(status().isOk());

        reclassify(id);

        JsonNode after = suggestions(id);
        assertThat(after).hasSize(1);
        assertThat(after.get(0).get("status").asText()).isEqualTo("DISMISSED");
        assertThat(categoryService.tree()).isEmpty();
        assertThat(json.readTree(mvc.perform(get("/api/books/" + id + "/classification")).andReturn().getResponse()
                .getContentAsString()).get("report").get("category").get("state").asText()).isEqualTo("NO_TAXONOMY");
    }

    @Test
    void whenTheOwnerCategorisedTheBookTheModelLeavesCategoriesAlone() throws Exception {
        taxonomy();
        UUID id = upload("Kotlin Domain Modeling", null);
        mvc.perform(put("/api/books/" + id + "/categories/" + categoryService.tree().get(1).id()))
                .andExpect(status().isOk()); // Cooking, by the owner
        controls.category = "Computing";
        controls.subcategory = "Software engineering";

        engine.runUntilIdle();

        JsonNode categories = categoriesOf(id).get("categories");
        assertThat(categories).hasSize(1);
        assertThat(categories.get(0).get("source").asText()).isEqualTo("USER");
        assertThat(decisionCalls(id, "organization/book-category")).isZero();
        assertThat(suggestions(id)).isEmpty();
    }

    @Test
    void aCategoryTheOwnerRemovedIsNotAssignedAgainAndANewRunReplacesTheModelsChoice() throws Exception {
        taxonomy();
        controls.category = "Computing";
        controls.subcategory = "Software engineering";
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/books/" + id + "/categories/" + software.id())).andExpect(status().isOk());
        controls.subcategory = "Hardware";

        reclassify(id);

        JsonNode categories = categoriesOf(id);
        assertThat(categories.get("categories")).hasSize(1);
        assertThat(categories.get("categories").get(0).get("name").asText()).isEqualTo("Hardware");
        assertThat(categories.get("rejected")).hasSize(1);
        assertThat(categories.get("rejected").get(0).get("name").asText()).isEqualTo("Software engineering");
    }
}
