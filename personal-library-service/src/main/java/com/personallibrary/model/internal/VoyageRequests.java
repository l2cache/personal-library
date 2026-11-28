package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.EmbeddingGateway;

import tools.jackson.databind.JsonNode;

/**
 * The wire format of the Voyage embeddings API ({@code POST /v1/embeddings}), without any I/O: the request body and
 * the reading of the response, so both can be tested against fixed documents.
 */
final class VoyageRequests {

    static final String PATH = "/v1/embeddings";

    private VoyageRequests() {
    }

    /** {@code input_type} of a purpose: Voyage prepends a different prompt to documents and to queries. */
    static String inputType(EmbeddingGateway.Purpose purpose) {
        return purpose == EmbeddingGateway.Purpose.QUERY ? "query" : "document";
    }

    /**
     * The request body. {@code output_dimension} is sent only when the catalog names a size; the models of the 4 series
     * take 256, 512, 1024 (default) or 2048. {@code truncation} is off so that an over-long text is an error rather
     * than a silently cut text (the chunker keeps every text far below the model's context).
     */
    static Map<String, Object> body(String model, Integer dimensions, List<String> texts,
            EmbeddingGateway.Purpose purpose) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("input", texts);
        body.put("model", model);
        body.put("input_type", inputType(purpose));
        body.put("truncation", false);
        if (dimensions != null) {
            body.put("output_dimension", dimensions);
        }
        return body;
    }

    /** The vectors of a response in the order of the request's inputs ({@code index} decides, not the list order). */
    static List<float[]> vectors(JsonNode response, int expected) {
        JsonNode data = response.get("data");
        if (data == null || !data.isArray() || data.size() != expected) {
            throw new IllegalStateException("Voyage answered " + (data == null ? "no data" : data.size() + " vectors")
                    + " for " + expected + " texts");
        }
        float[][] ordered = new float[expected][];
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            JsonNode embedding = item.get("embedding");
            if (index < 0 || index >= expected || ordered[index] != null || embedding == null
                    || !embedding.isArray()) {
                throw new IllegalStateException("Voyage answered an unusable vector (index " + index + ")");
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            ordered[index] = vector;
        }
        List<float[]> vectors = new ArrayList<>(expected);
        for (float[] vector : ordered) {
            vectors.add(vector);
        }
        return vectors;
    }

    static int totalTokens(JsonNode response) {
        return response.path("usage").path("total_tokens").asInt(0);
    }
}
