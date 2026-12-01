package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * The offline answers of {@code discovery/prerequisites} and {@code discovery/next-reads}.
 *
 * <p>{@code discovery/prerequisites}: for every prerequisite given, an explanation that names it and the concept it is
 * needed for, citing the first passage given for it, and an overview that cites the first passage of the first
 * prerequisite. Words in the topic switch behaviours that tests need: {@code UNSUPPORTED} (the first explanation is one the
 * claim check does not accept), {@code FOREIGNLABEL} (the first explanation also cites a label that is no passage of the
 * prerequisite), {@code BADJSON} (never valid JSON), {@code GENFAIL} (the call is rejected).
 *
 * <p>{@code discovery/next-reads}: for every book given, a reason that repeats the question and cites the first passage of
 * the book. The same words in the question: {@code UNSUPPORTED}, {@code FOREIGNLABEL} (the first book cites the first
 * passage of the second), {@code BADJSON}, {@code GENFAIL}.
 */
@Configuration
class DiscoveryStubs {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    StubResponder prerequisitesStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return PrerequisitesFinder.PROMPT;
            }

            @Override
            public String respond(Request request) {
                String topic = text(request.variables().get("topic"));
                guard(topic);
                if (topic.contains("BADJSON")) {
                    return "This is not the JSON the schema asks for.";
                }
                List<Map<String, Object>> steps = new ArrayList<>();
                String firstLabel = null;
                for (Object step : list(request.variables().get("steps"))) {
                    Map<?, ?> s = (Map<?, ?>) step;
                    List<String> labels = labels(text(s.get("labels")));
                    if (labels.isEmpty()) {
                        continue;
                    }
                    firstLabel = firstLabel == null ? labels.get(0) : firstLabel;
                    boolean first = steps.isEmpty();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", text(s.get("id")));
                    out.put("explanation", text(s.get("concept")) + " is needed before " + text(s.get("requiredFor"))
                            + " because the author builds on it" + (first && topic.contains("UNSUPPORTED")
                                    ? " UNSUPPORTED" : "") + ".");
                    List<String> own = new ArrayList<>(List.of(labels.get(0)));
                    if (first && topic.contains("FOREIGNLABEL")) {
                        own.add("P99");
                    }
                    out.put("labels", own);
                    steps.add(out);
                }
                Map<String, Object> answer = new LinkedHashMap<>();
                boolean order = Boolean.TRUE.equals(request.variables().get("orderNeeded"));
                answer.put("overview", firstLabel == null || !order ? null : "Learn the prerequisites in the order listed before "
                        + "turning to the topic itself.");
                answer.put("overviewLabels", firstLabel == null || !order ? List.of() : List.of(firstLabel));
                answer.put("steps", steps);
                return JSON.writeValueAsString(answer);
            }
        };
    }

    @Bean
    StubResponder nextReadsStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return NextReadsFinder.PROMPT;
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                guard(question);
                if (question.contains("BADJSON")) {
                    return "This is not the JSON the schema asks for.";
                }
                List<Object> books = list(request.variables().get("books"));
                List<Map<String, Object>> reads = new ArrayList<>();
                for (int i = 0; i < books.size(); i++) {
                    Map<?, ?> book = (Map<?, ?>) books.get(i);
                    String label = firstLabel(book);
                    if (i == 0 && question.contains("FOREIGNLABEL") && books.size() > 1) {
                        label = firstLabel((Map<?, ?>) books.get(1));
                    }
                    Map<String, Object> read = new LinkedHashMap<>();
                    read.put("book", text(book.get("key")));
                    read.put("reason", "For your question \"" + question + "\" this book offers passages that bear on it"
                            + (i == 0 && question.contains("UNSUPPORTED") ? " UNSUPPORTED" : "") + ".");
                    read.put("labels", label == null ? List.of() : List.of(label));
                    reads.add(read);
                }
                return JSON.writeValueAsString(Map.of("reads", reads));
            }
        };
    }

    @Bean
    StubResponder approachesStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return ApproachesFinder.PROMPT;
            }

            @Override
            public String respond(Request request) {
                String topic = text(request.variables().get("topic"));
                guard(topic);
                if (topic.contains("BADJSON")) {
                    return "This is not the JSON the schema asks for.";
                }
                List<Map<String, Object>> items = new ArrayList<>();
                boolean first = true;
                for (Object pair : list(request.variables().get("pairs"))) {
                    Map<?, ?> p = (Map<?, ?>) pair;
                    List<Object> sides = list(p.get("sides"));
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (int i = 0; i < sides.size(); i++) {
                        Map<?, ?> side = (Map<?, ?>) sides.get(i);
                        String label = firstLabel(side);
                        if (first && i == 0 && topic.contains("FOREIGNLABEL") && sides.size() > 1) {
                            label = firstLabel((Map<?, ?>) sides.get(1));
                        }
                        Map<String, Object> o = new LinkedHashMap<>();
                        o.put("author", text(side.get("key")));
                        o.put("position", text(side.get("author")) + " holds a position on " + text(p.get("concept"))
                                + (first && i == 0 && topic.contains("UNSUPPORTED") ? " UNSUPPORTED" : "") + ".");
                        o.put("assumptions", List.of(text(side.get("author")) + " assumes the setting of "
                                + text(p.get("concept")) + "."));
                        o.put("labels", label == null ? List.of() : List.of(label));
                        out.add(o);
                    }
                    items.add(Map.of("pair", text(p.get("id")), "title", "Views on " + text(p.get("concept")), "sides", out));
                    first = false;
                }
                return JSON.writeValueAsString(Map.of("items", items));
            }
        };
    }

    private static void guard(String text) {
        if (text.contains("GENFAIL")) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_REJECTED", "The stub refuses this synthesis");
        }
    }

    private static String firstLabel(Map<?, ?> book) {
        List<Object> passages = list(book.get("passages"));
        return passages.isEmpty() ? null : text(((Map<?, ?>) passages.get(0)).get("label"));
    }

    private static List<String> labels(String joined) {
        List<String> labels = new ArrayList<>();
        for (String label : joined.split("\\s*,\\s*")) {
            if (!label.isBlank()) {
                labels.add(label);
            }
        }
        return labels;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return value instanceof List<?> l ? (List<Object>) l : List.of();
    }
}
