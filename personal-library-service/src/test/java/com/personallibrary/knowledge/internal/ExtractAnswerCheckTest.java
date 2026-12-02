package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.personallibrary.processing.BookIndex.PlacedChunk;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The model's answer is checked before it is stored: whatever it says, checking it never throws. */
class ExtractAnswerCheckTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final PlacedChunk CHUNK = new PlacedChunk(UUID.randomUUID(), UUID.randomUUID(), "BODY", "S", "S", 0,
            0, 100, 1, 1, "text of the chunk", "h");

    private final ExtractKnowledgeStage stage = new ExtractKnowledgeStage(null, null, null, null, null, JSON, null);

    @Test
    void aRelationNamingAConceptDroppedForTheCapIsDroppedWithoutFailing() throws Exception {
        StringBuilder concepts = new StringBuilder();
        for (int i = 0; i <= KnowledgeRules.MAX_CONCEPTS_PER_PART; i++) {
            concepts.append(i == 0 ? "" : ",").append(concept("concept " + i));
        }
        // the last concept is beyond the cap; the relation names it and has no label
        String answer = "{\"concepts\":[" + concepts + "],\"relations\":[{\"from\":\"concept 0\",\"to\":\"concept "
                + KnowledgeRules.MAX_CONCEPTS_PER_PART + "\",\"type\":\"PART_OF\"},"
                + "{\"from\":\"concept 0\",\"to\":\"concept 1\",\"type\":\"PART_OF\"}],\"references\":[]}";

        JsonNode stored = JSON.readTree(stage.parse(answer, Map.of("C1", CHUNK)));

        assertThat(stored.path("concepts")).hasSize(KnowledgeRules.MAX_CONCEPTS_PER_PART);
        assertThat(stored.path("relations")).hasSize(1);
        assertThat(stored.path("relations").get(0).path("to").asString()).isEqualTo("concept 1");
        assertThat(stored.path("relations").get(0).path("chunk").asString()).isEqualTo(CHUNK.id().toString());
    }

    @Test
    void aRelationNamingAConceptWithoutAPlaceInTheTextIsDropped() throws Exception {
        String answer = "{\"concepts\":[" + concept("kept") + ",{\"name\":\"floating\",\"description\":\"d\","
                + "\"mentions\":[]}],\"relations\":[{\"from\":\"kept\",\"to\":\"floating\",\"type\":\"PART_OF\"}],"
                + "\"references\":[]}";

        JsonNode stored = JSON.readTree(stage.parse(answer, Map.of("C1", CHUNK)));

        assertThat(stored.path("concepts")).hasSize(1);
        assertThat(stored.path("relations")).isEmpty();
    }

    private static String concept(String name) {
        return "{\"name\":\"" + name + "\",\"description\":\"d\",\"mentions\":[{\"label\":\"C1\",\"kind\":\"DEFINES\","
                + "\"statement\":\"s\"}]}";
    }
}
