package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** "Dismiss" hides a suggestion for this book; "Never suggest this category" hides the path for the whole library. */
class SuggestionBanIT extends AbstractClassifyIT {

    private JsonNode open() throws Exception {
        return json.readTree(mvc.perform(get("/api/category-suggestions").param("status", "OPEN")).andReturn().getResponse()
                .getContentAsString()).get("items");
    }

    @Test
    void dismissIsPerBookAndNeverIsLibraryWide() throws Exception {
        UUID first = uploadAndClassify("Kotlin Domain Modeling");
        UUID second = uploadAndClassify("Kotlin Coroutines Handbook");
        assertThat(open()).hasSize(2);

        String firstSuggestion = null;
        for (JsonNode s : open()) {
            if (s.get("bookId").asText().equals(first.toString())) {
                firstSuggestion = s.get("id").asText();
            }
        }
        mvc.perform(post("/api/category-suggestions/" + firstSuggestion + "/dismiss")).andExpect(status().isOk());
        assertThat(open()).hasSize(1);
        assertThat(open().get(0).get("bookId").asText()).isEqualTo(second.toString());

        String secondSuggestion = open().get(0).get("id").asText();
        mvc.perform(post("/api/category-suggestions/" + secondSuggestion + "/never")).andExpect(status().isOk());
        assertThat(open()).isEmpty();

        uploadAndClassify("Kotlin Native Handbook");
        assertThat(open()).as("the banned path does not come back for any book").isEmpty();
    }

    @Test
    void anUnknownSuggestionIsA404NotA500() throws Exception {
        UUID unknown = UUID.randomUUID();
        mvc.perform(post("/api/category-suggestions/" + unknown + "/accept")).andExpect(status().isNotFound());
        mvc.perform(post("/api/category-suggestions/" + unknown + "/dismiss")).andExpect(status().isNotFound());
        mvc.perform(post("/api/category-suggestions/" + unknown + "/never")).andExpect(status().isNotFound());
    }
}
