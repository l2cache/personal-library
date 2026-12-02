package com.personallibrary.conversation.internal;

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
import com.personallibrary.shared.SafeText;

/**
 * The offline answers of {@code answer/compare} and {@code answer/repair-comparison}.
 *
 * <p>{@code answer/compare}: for every author that has passages, a definition, a position, and (with at least two and
 * three passages) an assumption and a limitation, each citing a passage of that author, and one proposed disagreement
 * between the positions of the first two authors. Words in the question switch behaviours that tests need:
 * {@code CROSSCITE} (a position also cites the first passage of the second author), {@code ONLYFOREIGN} (a limitation that
 * cites only the second author's passage), {@code OVERLIMIT} (seven more definitions), {@code UNSUPPORTED} (the first
 * author's position is one the claim check does not accept), {@code DIFFERENTTOPICS} (relation DIFFERENT_TOPICS, no
 * disagreement), {@code BADREF} and {@code SAMEAUTHOR} (a proposal that names an unknown item, or two items of one author),
 * {@code MANYDISAGREE} (eight proposals), {@code AUTHORNAMES} (the authors are named by their names, as the real model did
 * before the schema listed the keys) and {@code BADAUTHOR} (an author that is not in the comparison), {@code NOSTATEMENTS} (every statement of the second author cites only the first
 * author's passage), {@code BADJSON} (never valid JSON), {@code BADJSONONCE} (not valid on the first
 * try), {@code TRUNCATE} (cut off at the output limit on the first try); {@code AGREEING}, {@code ALTERNATIVE},
 * {@code UNRELATED}, {@code UNSURE} and {@code STANCEFAIL} are put into the second author's position, where the stance stub
 * reads them.
 *
 * <p>{@code answer/repair-comparison}: a flagged item is rewritten without the word {@code UNSUPPORTED} and keeps its
 * labels; {@code KEEPME} in the question leaves it as it is, {@code REMOVEITEM} removes it, {@code REPAIRFAIL} makes the
 * call fail, {@code REPAIRBAD} makes it return a label of another author.
 */
@Configuration
class CompareStubs {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> STANCE_WORDS = List.of("AGREEING", "ALTERNATIVE", "UNRELATED", "UNSURE", "STANCEFAIL");

    @Bean
    StubResponder compareStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return "answer/compare";
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                boolean retry = Boolean.TRUE.equals(request.variables().get("retry"));
                if (question.contains("BADJSON") && (!question.contains("BADJSONONCE") || !retry)) {
                    return "This is not the JSON the schema asks for.";
                }
                if (question.contains("TRUNCATE") && !retry) {
                    return "{\"topic\": \"cut";
                }
                return compare(question, list(request.variables().get("units")), text(request.variables().get("answerLanguage")));
            }

            @Override
            public String finishReason(Request request, String answer) {
                boolean retry = Boolean.TRUE.equals(request.variables().get("retry"));
                return text(request.variables().get("question")).contains("TRUNCATE") && !retry ? "length" : "stop";
            }
        };
    }

    @Bean
    StubResponder compareRepairStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return "answer/repair-comparison";
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                if (question.contains("REPAIRFAIL")) {
                    throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_REJECTED",
                            "The stub refuses to repair this comparison");
                }
                List<Map<String, Object>> revisions = new ArrayList<>();
                for (Object flagged : list(request.variables().get("flagged"))) {
                    Map<?, ?> item = map(flagged);
                    String itemText = text(item.get("text"));
                    if (question.contains("KEEPME") || itemText.contains("KEEPME")) {
                        continue;
                    }
                    Map<String, Object> revision = new LinkedHashMap<>();
                    revision.put("id", text(item.get("id")));
                    boolean remove = question.contains("REMOVEITEM");
                    revision.put("remove", remove);
                    revision.put("term", null);
                    revision.put("text", remove ? null : itemText.replace("UNSUPPORTED", "").replaceAll("\\s+", " ").strip());
                    List<String> labels = new ArrayList<>();
                    if (!remove) {
                        for (String label : text(item.get("labels")).split("\\s*,\\s*")) {
                            if (!label.isBlank()) {
                                labels.add(label);
                            }
                        }
                        if (question.contains("REPAIRBAD")) {
                            labels.add("P99");
                        }
                    }
                    revision.put("labels", labels);
                    revisions.add(revision);
                }
                return JSON.writeValueAsString(Map.of("revisions", revisions));
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static String compare(String question, List<?> units, String language) {
        List<Map<String, Object>> authors = new ArrayList<>();
        List<String[]> firstLabels = new ArrayList<>(); // key, label of the first passage
        Map<String, Object> proposalSides = new LinkedHashMap<>();
        int index = 0;
        for (Object u : units) {
            Map<?, ?> unit = map(u);
            List<?> passages = list(unit.get("passages"));
            if (passages.isEmpty()) {
                continue;
            }
            index++;
            String key = text(unit.get("key"));
            String prefix = "a" + index;
            Map<?, ?> p1 = map(passages.get(0));
            String label1 = text(p1.get("label"));
            firstLabels.add(new String[] {key, label1});
            Map<String, Object> author = new LinkedHashMap<>();
            author.put("author", question.contains("AUTHORNAMES") ? text(unit.get("name"))
                    : question.contains("BADAUTHOR") ? "Somebody Else" : key);
            author.put("definitions", new ArrayList<>(List.of(item(prefix + "d1", "Term " + index,
                    "According to " + title(p1) + ", " + sentence(p1) + ".", List.of(label1)))));
            author.put("assumptions", new ArrayList<>());
            author.put("limitations", new ArrayList<>());
            String position = "The author of " + title(p1) + " holds that " + lower(sentence(p1)) + ".";
            if (index == 1 && question.contains("UNSUPPORTED")) {
                position += " This is UNSUPPORTED by the passage.";
            }
            if (index == 2) {
                for (String word : STANCE_WORDS) {
                    if (question.contains(word)) {
                        position += " " + word + ".";
                    }
                }
            }
            List<String> positionLabels = new ArrayList<>(List.of(label1));
            author.put("positions", new ArrayList<>(List.of(item(prefix + "p1", null, position, positionLabels))));
            if (passages.size() > 1) {
                Map<?, ?> p2 = map(passages.get(1));
                ((List<Object>) author.get("assumptions")).add(item(prefix + "a1", null,
                        "The author assumes that " + lower(sentence(p2)) + ".", List.of(text(p2.get("label")))));
            }
            if (passages.size() > 2) {
                Map<?, ?> p3 = map(passages.get(2));
                ((List<Object>) author.get("limitations")).add(item(prefix + "l1", null,
                        "The author limits this: " + lower(sentence(p3)) + ".", List.of(text(p3.get("label")))));
            }
            if (index == 1 && question.contains("OVERLIMIT")) {
                for (int i = 2; i <= 8; i++) {
                    ((List<Object>) author.get("definitions")).add(item(prefix + "d" + i, "Term " + i,
                            "Another definition number " + i + " of the same author.", List.of(label1)));
                }
            }
            authors.add(author);
            proposalSides.put(key, author);
        }
        if (authors.size() >= 2 && question.contains("CROSSCITE")) {
            ((List<Map<String, Object>>) authors.get(0).get("positions")).get(0)
                    .put("labels", List.of(firstLabels.get(0)[1], firstLabels.get(1)[1]));
        }
        if (authors.size() >= 2 && question.contains("NOSTATEMENTS")) {
            // every statement of the second author cites only the first author's passage, so none of them survives
            for (String category : List.of("definitions", "assumptions", "limitations", "positions")) {
                for (Object i : (List<Object>) authors.get(1).get(category)) {
                    ((Map<String, Object>) i).put("labels", List.of(firstLabels.get(0)[1]));
                }
            }
        }
        if (authors.size() >= 2 && question.contains("ONLYFOREIGN")) {
            ((List<Object>) authors.get(0).get("limitations")).add(item("a1lx", null,
                    "A limit that only the other author's passage shows.", List.of(firstLabels.get(1)[1])));
        }
        List<Map<String, Object>> disagreements = new ArrayList<>();
        boolean different = question.contains("DIFFERENTTOPICS");
        if (authors.size() >= 2 && !different) {
            int count = question.contains("MANYDISAGREE") ? 8 : 1;
            for (int i = 0; i < count; i++) {
                disagreements.add(Map.of("topic", "the question", "summary", "The two authors hold opposing views.",
                        "left", "a1p1", "right", "a2p1"));
            }
            if (question.contains("BADREF")) {
                disagreements.add(Map.of("topic", "the question", "summary", "Names nothing.", "left", "a1p1", "right",
                        "zzz"));
            }
            if (question.contains("SAMEAUTHOR")) {
                disagreements.add(Map.of("topic", "the question", "summary", "One author against itself.", "left", "a1p1",
                        "right", "a1d1"));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("topic", "the question");
        result.put("topicRelation", different ? "DIFFERENT_TOPICS" : "SAME_TOPIC");
        result.put("relationNote", (different ? "The authors write about different subjects." : "The authors share the subject.") + " [" + language + "]");
        result.put("authors", authors);
        result.put("disagreements", disagreements);
        return JSON.writeValueAsString(result);
    }

    private static Map<String, Object> item(String id, String term, String text, List<String> labels) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("term", term);
        item.put("text", text);
        item.put("labels", new ArrayList<>(labels));
        return item;
    }

    private static String title(Map<?, ?> passage) {
        return text(passage.get("title")).isBlank() ? "the book" : text(passage.get("title"));
    }

    /** The passage's first sentence without its full stop; the text of a passage is under {@code text}. */
    private static String sentence(Map<?, ?> passage) {
        String flat = text(passage.get("text")).replaceAll("\\s+", " ").strip();
        int dot = flat.indexOf(". ");
        String sentence = dot > 0 ? flat.substring(0, dot) : flat;
        if (sentence.length() > 200) {
            sentence = SafeText.cut(sentence, 200).stripTrailing();
        }
        sentence = sentence.replaceAll("[.!?]+$", "");
        return sentence.isEmpty() ? "it is described" : sentence;
    }

    private static String lower(String text) {
        return text.isEmpty() ? text : Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> m ? m : Map.of();
    }
}
