package com.personallibrary.model;

import java.util.function.Function;

/**
 * A tool the model may call during {@link GenerationGateway#withTools}.
 *
 * @param inputSchemaJson JSON schema of the arguments
 * @param handler         receives the arguments as JSON and returns the result text shown to the model
 */
public record GenerationTool(String name, String description, String inputSchemaJson,
        Function<String, String> handler) {
}
