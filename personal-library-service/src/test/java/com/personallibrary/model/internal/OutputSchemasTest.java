package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A schema file may mark a property whose values the request supplies; the vendor only ever sees the enum. */
class OutputSchemasTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String AUTHOR_OF = "/properties/authors/items/properties/author";

    private static String resource(String path) throws IOException {
        try (var in = OutputSchemasTest.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void aMarkedPropertyBecomesAnEnumOfTheValuesOfTheRequest() throws IOException {
        String schema = OutputSchemas.withEnums(JSON, resource("/prompts/schemas/compare.json"),
                Map.of("authors", List.of("A1", "A2")));

        JsonNode author = JSON.readTree(schema).at(AUTHOR_OF);
        assertThat(author.path("enum")).extracting(JsonNode::asString).containsExactly("A1", "A2");
        assertThat(schema).doesNotContain(OutputSchemas.MARK);
    }

    @Test
    void aMarkedPropertyWithoutValuesIsAPlainString() throws IOException {
        String schema = OutputSchemas.withEnums(JSON, resource("/prompts/schemas/compare.json"), Map.of());

        JsonNode author = JSON.readTree(schema).at(AUTHOR_OF);
        assertThat(author.has("enum")).isFalse();
        assertThat(author.path("type").asString()).isEqualTo("string");
        assertThat(schema).doesNotContain(OutputSchemas.MARK);
    }

    @Test
    void aSchemaWithoutAMarkIsLeftAlone() {
        String schema = "{ \"type\": \"object\" }";

        assertThat(OutputSchemas.withEnums(JSON, schema, Map.of("authors", List.of("A1")))).isSameAs(schema);
    }

    @Test
    void theRealAnswerThatNamedTheAuthorsByNameDoesNotSatisfyTheSchemaOfTheRequest() throws IOException {
        JsonNode fixture = JSON.readTree(resource("/fixtures/compare/real-answer-authors-by-name.json"));
        String answer = fixture.path("response").asString();
        String open = resource("/prompts/schemas/compare.json");
        String listed = OutputSchemas.withEnums(JSON, open, Map.of("authors", List.of("A1", "A2")));

        assertThat(OutputSchemaValidator.violations(OutputSchemas.withEnums(JSON, open, Map.of()), answer))
                .as("what the schema allowed when the answer was written").isEmpty();
        assertThat(OutputSchemaValidator.violations(listed, answer)).isNotEmpty();
    }
}
