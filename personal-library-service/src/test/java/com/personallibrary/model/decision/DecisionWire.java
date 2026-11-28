package com.personallibrary.model.decision;

import java.util.List;
import java.util.Map;

import com.personallibrary.model.decision.MockVendorServer.Recorded;
import com.personallibrary.model.decision.MockVendorServer.Reply;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds vendor replies from the request a mock server received, so a test can answer whatever was asked. */
final class DecisionWire {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static final String MESSAGE = "I was charged twice for my subscription this month. Please refund the extra charge.";

    private DecisionWire() {
    }

    static JsonNode body(Recorded request) {
        return JSON.readTree(request.body());
    }

    /** A TypeSafe answer to every question of the request: noul 0.98, the first choice 0.8, the top score level. */
    static Reply typeSafeAnswers(Recorded request) {
        JsonNode questions = body(request).get("questions");
        StringBuilder answers = new StringBuilder();
        for (String name : questions.propertyNames()) {
            JsonNode q = questions.get(name);
            if (answers.length() > 0) {
                answers.append(',');
            }
            answers.append('"').append(name).append("\":");
            switch (q.get("type").asString()) {
                case "noul" -> answers.append("{\"type\":\"noul\",\"noul\":0.98}");
                case "choice" -> {
                    List<String> names = q.get("criteria").propertyNames().stream().toList();
                    StringBuilder probabilities = new StringBuilder();
                    for (int i = 0; i < names.size(); i++) {
                        probabilities.append(i == 0 ? "" : ",").append('"').append(names.get(i)).append("\":")
                                .append(i == 0 ? "0.8" : String.valueOf(0.2 / (names.size() - 1)));
                    }
                    answers.append("{\"type\":\"choice\",\"choice\":\"").append(names.get(0))
                            .append("\",\"confidence\":0.7,\"probabilities\":{").append(probabilities).append("}}");
                }
                default -> {
                    int levels = q.get("criteria").size();
                    StringBuilder probabilities = new StringBuilder();
                    StringBuilder legend = new StringBuilder();
                    for (int i = 0; i < levels; i++) {
                        probabilities.append(i == 0 ? "" : ",").append('"').append(i).append("\":")
                                .append(i == levels - 1 ? "0.8" : String.valueOf(0.2 / (levels - 1)));
                        legend.append(i == 0 ? "" : ",").append('"').append(i).append("\":\"level ").append(i)
                                .append('"');
                    }
                    answers.append("{\"type\":\"score\",\"score\":").append(levels - 1 - 0.2 / (levels - 1))
                            .append(",\"confidence\":0.55,\"legend\":{").append(legend).append("},\"probabilities\":{")
                            .append(probabilities).append("}}");
                }
            }
        }
        return Reply.json("{\"model\":\"jev-1.14.0\",\"answers\":{" + answers
                + "},\"usage\":{\"input_tokens\":120,\"output_tokens\":12}}");
    }

    /** An OpenAI answer to every question of the request, shaped like the documented example. */
    static Reply openAiAnswers(Recorded request) {
        JsonNode questions = body(request).get("questions");
        StringBuilder answers = new StringBuilder();
        for (JsonNode q : questions) {
            if (answers.length() > 0) {
                answers.append(',');
            }
            String name = q.get("name").asString();
            switch (q.get("type").asString()) {
                case "predicate" -> answers.append("{\"type\":\"predicate\",\"name\":\"").append(name)
                        .append("\",\"probability\":0.97}");
                case "choice" -> {
                    JsonNode choices = q.get("choices");
                    String first = choices.get(0).get("value").asString();
                    String second = choices.get(1).get("value").asString();
                    answers.append("{\"type\":\"choice\",\"name\":\"").append(name).append("\",\"choice\":\"")
                            .append(first).append("\",\"confidence\":0.62,\"probabilities\":[{\"value\":\"")
                            .append(first).append("\",\"probability\":0.62},{\"value\":\"").append(second)
                            .append("\",\"probability\":0.38}]}");
                }
                default -> {
                    int top = q.get("levels").size() - 1;
                    answers.append("{\"type\":\"score\",\"name\":\"").append(name).append("\",\"score\":").append(top)
                            .append(",\"confidence\":0.71,\"probabilities\":[{\"value\":").append(top)
                            .append(",\"label\":\"").append(q.get("levels").get(top).get("label").asString())
                            .append("\",\"probability\":0.71}]}");
                }
            }
        }
        return Reply.json("{\"model\":\"gpt-6-luna\",\"answers\":[" + answers + "],\"usage\":{\"input_tokens\":88,"
                + "\"input_tokens_details\":{\"cached_tokens\":64,\"cache_write_tokens\":0},\"output_tokens\":0,"
                + "\"output_tokens_details\":{\"reasoning_tokens\":0},\"total_tokens\":88}}");
    }

    static Map<String, String> retryAfterMs(long ms) {
        return Map.of("retry-after-ms", String.valueOf(ms));
    }
}
