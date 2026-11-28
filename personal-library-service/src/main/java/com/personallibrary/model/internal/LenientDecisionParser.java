package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a decision response body question by question. Spring AI's response objects refuse a whole response when one
 * answer is invalid (an option that was not offered, a missing answer), which would throw away the answers that were
 * paid for. When that happens the vendor adapter falls back to this parser on the body it captured: valid answers are
 * kept and each invalid one becomes {@link DecisionVendor.RawInvalid}, which the acceptance step turns into a failed
 * question.
 */
final class LenientDecisionParser {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LenientDecisionParser() {
    }

    static JsonNode parse(byte[] body) {
        try {
            return JSON.readTree(body);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** TypeSafe: {@code answers} is an object keyed by question name; {@code usage.input_tokens/output_tokens}. */
    static DecisionVendor.Response typeSafe(DecisionVendor.Request request, JsonNode body) {
        JsonNode answers = body.path("answers");
        Map<String, DecisionVendor.Raw> raw = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            raw.put(q.vendorName(), typeSafeAnswer(q, answers.get(q.vendorName())));
        }
        JsonNode usage = body.path("usage");
        return new DecisionVendor.Response(raw, text(body.get("model"), request.model()),
                TokenUsage.of(usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0)),
                Map.of());
    }

    private static DecisionVendor.Raw typeSafeAnswer(DecisionRenderer.RenderedQuestion q, JsonNode a) {
        if (a == null || a.isNull() || a.isMissingNode()) {
            return missing(q);
        }
        String type = text(a.get("type"), "");
        return switch (q.type()) {
            case YES_NO -> type.equals("noul") && a.path("noul").isNumber()
                    ? new DecisionVendor.RawYesNo(a.get("noul").asDouble()) : wrong(q);
            case CHOICE -> {
                if (!type.equals("choice") || !a.path("choice").isString()) {
                    yield wrong(q);
                }
                Map<String, Double> probabilities = new LinkedHashMap<>();
                a.path("probabilities").properties().forEach(e -> probabilities.put(e.getKey(),
                        e.getValue().asDouble()));
                yield new DecisionVendor.RawChoice(a.get("choice").asString(),
                        a.path("confidence").isNumber() ? a.get("confidence").asDouble() : null, probabilities);
            }
            case SCORE -> {
                if (!type.equals("score") || !a.path("score").isNumber()) {
                    yield wrong(q);
                }
                List<Double> probabilities = new ArrayList<>();
                for (int i = 0; i < q.levels().size(); i++) {
                    probabilities.add(a.path("probabilities").path(String.valueOf(i)).asDouble(0));
                }
                yield new DecisionVendor.RawScore(a.get("score").asDouble(), argmax(probabilities),
                        a.path("confidence").isNumber() ? a.get("confidence").asDouble() : null, probabilities);
            }
        };
    }

    /** OpenAI: {@code answers} is an array of answers carrying the question's {@code name}. */
    static DecisionVendor.Response openAi(DecisionVendor.Request request, JsonNode body) {
        Map<String, JsonNode> byName = new LinkedHashMap<>();
        for (JsonNode a : body.path("answers")) {
            byName.put(text(a.get("name"), ""), a);
        }
        Map<String, DecisionVendor.Raw> raw = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            raw.put(q.vendorName(), openAiAnswer(q, byName.get(q.vendorName())));
        }
        JsonNode usage = body.path("usage");
        Integer cached = usage.path("input_tokens_details").path("cached_tokens").isNumber()
                ? usage.path("input_tokens_details").path("cached_tokens").asInt() : null;
        return new DecisionVendor.Response(raw, text(body.get("model"), request.model()),
                new TokenUsage(usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0), cached,
                        null, null),
                Map.of());
    }

    private static DecisionVendor.Raw openAiAnswer(DecisionRenderer.RenderedQuestion q, JsonNode a) {
        if (a == null || a.isNull()) {
            return missing(q);
        }
        String type = text(a.get("type"), "");
        if (type.equals("refusal")) {
            return new DecisionVendor.RawRefusal(text(a.get("reason"), null));
        }
        return switch (q.type()) {
            case YES_NO -> type.equals("predicate") && a.path("probability").isNumber()
                    ? new DecisionVendor.RawYesNo(a.get("probability").asDouble()) : wrong(q);
            case CHOICE -> {
                if (!type.equals("choice") || !a.path("choice").isString()) {
                    yield wrong(q);
                }
                Map<String, Double> probabilities = new LinkedHashMap<>();
                for (JsonNode p : a.path("probabilities")) {
                    probabilities.put(text(p.get("value"), ""), p.path("probability").asDouble(0));
                }
                yield new DecisionVendor.RawChoice(a.get("choice").asString(),
                        a.path("confidence").isNumber() ? a.get("confidence").asDouble() : null, probabilities);
            }
            case SCORE -> {
                if (!type.equals("score") || !a.path("score").isNumber()) {
                    yield wrong(q);
                }
                List<Double> probabilities = new ArrayList<>();
                for (int i = 0; i < q.levels().size(); i++) {
                    probabilities.add(0.0);
                }
                for (JsonNode p : a.path("probabilities")) {
                    int level = p.path("value").asInt(-1);
                    if (level >= 0 && level < probabilities.size()) {
                        probabilities.set(level, p.path("probability").asDouble(0));
                    }
                }
                yield new DecisionVendor.RawScore(a.get("score").asDouble(), argmax(probabilities),
                        a.path("confidence").isNumber() ? a.get("confidence").asDouble() : null, probabilities);
            }
        };
    }

    private static int argmax(List<Double> values) {
        int best = 0;
        for (int i = 1; i < values.size(); i++) {
            if (values.get(i) > values.get(best)) {
                best = i;
            }
        }
        return best;
    }

    private static String text(JsonNode node, String fallback) {
        return node != null && node.isString() ? node.asString() : fallback;
    }

    private static DecisionVendor.Raw missing(DecisionRenderer.RenderedQuestion q) {
        return new DecisionVendor.RawInvalid("The vendor returned no answer to question " + q.key());
    }

    private static DecisionVendor.Raw wrong(DecisionRenderer.RenderedQuestion q) {
        return new DecisionVendor.RawInvalid("The vendor answered question " + q.key() + " with the wrong type");
    }
}
