package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ItemCategory;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An answer of the real model to {@code answer/compare} ({@code fixtures/compare/real-answer-authors-by-name.json}, taken from
 * the model call log, passages left out): it named the authors by their names where the schema allowed any string, which a
 * stub that wrote the keys never showed.
 */
class RealCompareAnswerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theAnswerOfTheRealModelGivesStatementsToBothAuthors() throws IOException {
        JsonNode fixture;
        try (var in = RealCompareAnswerTest.class.getResourceAsStream("/fixtures/compare/real-answer-authors-by-name.json")) {
            fixture = JSON.readTree(in);
        }
        Map<String, String> authors = new LinkedHashMap<>();
        fixture.path("authors").properties().forEach(e -> authors.put(e.getKey(), e.getValue().asString()));
        Map<String, String> labels = new LinkedHashMap<>();
        fixture.path("labels").properties().forEach(e -> labels.put(e.getKey(), e.getValue().asString()));

        var valid = CompareResultValidator.validate(JSON, fixture.path("response").asString(), labels, authors, 5);

        assertThat(valid.dropped()).as("nothing of the real answer is left out").isEmpty();
        assertThat(CompareResultValidator.unusable(valid)).isFalse();
        for (String key : authors.keySet()) {
            var byCategory = valid.items().get(key);
            assertThat(byCategory.get(ItemCategory.DEFINITION)).as(key).isNotEmpty();
            assertThat(byCategory.get(ItemCategory.POSITION)).as(key).isNotEmpty();
        }
        assertThat(valid.items().get("A1").get(ItemCategory.DEFINITION).get(0).text())
                .as("the marker leaves no space before the full stop").endsWith("automated tests.");
        assertThat(valid.items().get("A1").get(ItemCategory.DEFINITION).get(0).labels()).containsExactly("P1");
    }
}
