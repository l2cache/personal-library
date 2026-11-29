package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * The vocabulary does not collect the leftovers of the model: a model tag that no book carries and the owner never
 * touched is removed when its last assignment goes; anything the owner touched or a collection uses stays. A tag the
 * owner deleted is not created again by a later run.
 */
class VocabularyHygieneIT extends AbstractClassifyIT {

    /** A name no other test (they share the database) can have used: letters only, as the vocabulary normalises them. */
    private String zy;
    private String zyLower;

    @BeforeEach
    void ownTagName() {
        StringBuilder suffix = new StringBuilder();
        for (char digit : Long.toString(System.nanoTime()).toCharArray()) {
            suffix.append((char) ('a' + (digit - '0')));
        }
        zyLower = "zymurgy" + suffix;
        zy = "Zymurgy" + suffix;
    }

    private int tagRows(String name) {
        return jdbc.queryForObject("SELECT count(*) FROM tag WHERE normalized_name = ?", Integer.class, name);
    }

    private void changeProposal(UUID id, String label) throws Exception {
        controls.labels = List.of(label);
        controls.applies.clear();
        controls.applies.put(label.toLowerCase(), 0.95);
        mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"nudge " + System.nanoTime() + "\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/books/" + id + "/classification/rerun")).andExpect(status().isAccepted());
        engine.runUntilIdle();
    }

    @Test
    void anUntouchedModelTagNoBookCarriesAnymoreIsRemoved() throws Exception {
        controls.labels = List.of(zy);
        controls.applies.put(zyLower, 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        assertThat(tagRows(zyLower)).isEqualTo(1);

        changeProposal(id, "Fermentation");

        assertThat(tags(id)).containsKey("Fermentation").doesNotContainKey(zy);
        assertThat(tagRows(zyLower)).as("pruned with its last model assignment").isZero();
    }

    @Test
    void aTagTheOwnerTouchedIsKept() throws Exception {
        controls.labels = List.of(zy);
        controls.applies.put(zyLower, 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        UUID zymurgy = UUID.fromString(tag(id, zy).get("id").asText());
        mvc.perform(patch("/api/tags/" + zymurgy).contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"Brewing science\"}")).andExpect(status().isOk());

        changeProposal(id, "Fermentation");

        assertThat(tagRows(zyLower)).as("described by the owner, so theirs").isEqualTo(1);
    }

    @Test
    void aTagASmartCollectionUsesIsNeverDeletedByAModelAction() throws Exception {
        controls.labels = List.of(zy);
        controls.applies.put(zyLower, 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        String zymurgy = tag(id, zy).get("id").asText();
        mvc.perform(post("/api/collections").contentType(MediaType.APPLICATION_JSON).content(
                "{\"name\":\"" + zy + " shelf " + System.nanoTime() + "\",\"kind\":\"SMART\",\"criteria\":{\"tagIds\":[\""
                        + zymurgy + "\"]}}")).andExpect(status().isCreated());

        changeProposal(id, "Fermentation");

        assertThat(tagRows(zyLower)).isEqualTo(1);
    }

    @Test
    void aTagTheOwnerRemovedFromABookIsRememberedAndKept() throws Exception {
        controls.labels = List.of(zy);
        controls.applies.put(zyLower, 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        UUID zymurgy = UUID.fromString(tag(id, zy).get("id").asText());
        mvc.perform(delete("/api/books/" + id + "/tags/" + zymurgy)).andExpect(status().isOk());

        changeProposal(id, "Fermentation");

        assertThat(tagRows(zyLower)).as("the rejection must be remembered").isEqualTo(1);
        assertThat(rejectedTags(id)).contains(zy);
    }

    @Test
    void aModelTagWithNoBookNeverAppearsInPickers() throws Exception {
        jdbc.update("INSERT INTO tag (id, name, normalized_name, origin) VALUES (gen_random_uuid(), 'Orphan', "
                + "'orphan', 'MODEL')");

        JsonNode all = json.readTree(mvc.perform(get("/api/tags")).andReturn().getResponse().getContentAsString());
        assertThat(all.get("items").toString()).doesNotContain("Orphan");
        assertThat(json.readTree(mvc.perform(get("/api/tags").param("q", "Orph")).andReturn().getResponse()
                .getContentAsString()).get("items")).isEmpty();
    }

    @Test
    void aTagTheOwnerDeletedIsNotCreatedAgainByALaterRunUntilTheyCreateItAgain() throws Exception {
        controls.labels = List.of(zy);
        controls.applies.put(zyLower, 0.95);
        UUID id = uploadAndClassify("Brewing Handbook");
        UUID zymurgy = UUID.fromString(tag(id, zy).get("id").asText());
        mvc.perform(delete("/api/tags/" + zymurgy)).andExpect(status().isNoContent());

        mvc.perform(post("/api/books/" + id + "/tags").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"nudge\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/books/" + id + "/classification/rerun").param("force", "true"))
                .andExpect(status().isAccepted());
        engine.runUntilIdle();

        assertThat(tags(id)).doesNotContainKey(zy);
        assertThat(tagRows(zyLower)).isZero();

        mvc.perform(post("/api/tags").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + zy + "\"}"))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tag_tombstone WHERE normalized_name = '" + zyLower + "'",
                Integer.class)).isZero();
    }
}
