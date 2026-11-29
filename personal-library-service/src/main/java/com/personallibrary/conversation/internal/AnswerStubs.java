package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The offline answers of the files of this module, so tests and the e2e stack run without a key and show what the
 * contract looks like.
 *
 * <ul>
 *   <li>{@code answer/answer}, {@code answer/explain}: one sentence per passage for the first two passages, "According
 *       to <i>title</i>, <i>first sentence of the passage</i> [P1].", with the grounding mode shaping the rest: nothing
 *       from general knowledge in strict mode (and "the selected sources do not address this question" without
 *       passages), a {@code <gk>} sentence after the book sentences in library-first mode, before them in general mode.
 *       Words in the question switch behaviours that tests need: {@code UNSUPPORTED} adds a cited sentence the claim
 *       check does not accept, {@code UNCITED} adds a claim without a citation, {@code KEEPME} makes the repair keep
 *       a flagged sentence, {@code MARKERS} adds a group {@code [P1, P2]} and a label that does not exist.</li>
 *   <li>{@code answer/repair}: the draft without the flagged sentences (except those that contain {@code KEEPME}).</li>
 *   <li>{@code answer/claim-support}: a sentence is substantive when it has at least four words and does not end with a
 *       question mark or a colon; it is not supported when it contains {@code UNSUPPORTED}.</li>
 *   <li>the three grounding files: never called on their own; they answer with their name so that the contract test of
 *       prompt files runs them.</li>
 * </ul>
 */
@Configuration
class AnswerStubs {

    private static final Pattern FENCED = Pattern.compile("<([a-z0-9]+)>\\s*(.*?)\\s*</\\1>", Pattern.DOTALL);

    @Bean
    StubResponder answerStubResponder() {
        return responder("answer/answer", false);
    }

    @Bean
    StubResponder explainStubResponder() {
        return responder("answer/explain", true);
    }

    @Bean
    StubResponder repairStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return "answer/repair";
            }

            @Override
            public String respond(Request request) {
                String draft = text(request.variables().get("draft"));
                for (Object flagged : list(request.variables().get("flagged"))) {
                    String sentence = text(map(flagged).get("sentence"));
                    if (!sentence.isBlank() && !sentence.contains("KEEPME")) {
                        draft = draft.replace(sentence, "");
                    }
                }
                String repaired = draft.replaceAll("[ \\t]{2,}", " ").replaceAll("(?m)^[ \\t]+|[ \\t]+$", "").strip();
                return repaired.isEmpty() ? "The passages establish nothing further on this question." : repaired;
            }
        };
    }

    @Bean
    StubResponder strictGroundingStub() {
        return grounding("answer/grounding-strict");
    }

    @Bean
    StubResponder libraryFirstGroundingStub() {
        return grounding("answer/grounding-library-first");
    }

    @Bean
    StubResponder generalGroundingStub() {
        return grounding("answer/grounding-general");
    }

    @Bean
    StubDecider claimSupportStubDecider() {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return ClaimSupport.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String sentence = lastFenced(question.text());
                    if (question.key().startsWith(StrictModeCheck.SUBSTANTIVE + "#")) {
                        String[] words = sentence.strip().split("\\s+");
                        boolean substantive = words.length >= 4 && !sentence.strip().endsWith("?")
                                && !sentence.strip().endsWith(":") && !sentence.startsWith("The selected sources do not");
                        verdicts.put(question.key(), StubDecider.yes(substantive ? 0.90 : 0.10));
                    } else {
                        verdicts.put(question.key(), StubDecider.yes(sentence.contains("UNSUPPORTED") ? 0.10 : 0.90));
                    }
                }
                return verdicts;
            }
        };
    }

    private static StubResponder responder(String id, boolean explain) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return id;
            }

            @Override
            public String respond(Request request) {
                return answer(request.variables(), explain);
            }
        };
    }

    private static StubResponder grounding(String id) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return id;
            }

            @Override
            public String respond(Request request) {
                return id;
            }
        };
    }

    static String answer(Map<String, Object> variables, boolean explain) {
        String question = text(variables.get("question"));
        String mode = text(variables.get("mode"));
        List<?> passages = list(variables.get("passages"));
        boolean strict = "STRICT_LIBRARY".equals(mode);
        List<String> sentences = new ArrayList<>();
        if (passages.isEmpty()) {
            sentences.add(strict ? "The selected sources do not address this question."
                    : "<gk>Your library has nothing on this, so this is general knowledge only.</gk>");
        } else {
            if ("GENERAL".equals(mode)) {
                sentences.add("<gk>In general terms this question has a well-known answer.</gk>");
            }
            for (int i = 0; i < Math.min(2, passages.size()); i++) {
                Map<?, ?> passage = map(passages.get(i));
                sentences.add((explain ? "In plain words, according to " : "According to ") + text(passage.get("title"))
                        + ", " + firstSentence(text(passage.get("text"))) + " [" + text(passage.get("label")) + "].");
            }
            if ("LIBRARY_FIRST".equals(mode)) {
                sentences.add("<gk>Beyond the books, a general remark applies.</gk>");
            }
            if (question.contains("UNSUPPORTED") || question.contains("KEEPME")) {
                sentences.add("This claim is UNSUPPORTED by the passages" + (question.contains("KEEPME") ? " KEEPME" : "")
                        + " [" + text(map(passages.get(0)).get("label")) + "].");
            }
            if (question.contains("UNCITED")) {
                sentences.add("An uncited statement about the subject matter.");
            }
            if (question.contains("MARKERS")) {
                sentences.add("Several passages agree [" + text(map(passages.get(0)).get("label")) + ", "
                        + (passages.size() > 1 ? text(map(passages.get(1)).get("label")) : "P1") + "] and one does not exist [P99].");
            }
        }
        return String.join(" ", sentences);
    }

    private static String firstSentence(String passageText) {
        String flat = passageText.replaceAll("\\s+", " ").strip();
        int dot = flat.indexOf(". ");
        String sentence = dot > 0 ? flat.substring(0, dot) : flat;
        if (sentence.length() > 220) {
            sentence = sentence.substring(0, 220).stripTrailing();
        }
        return sentence.replaceAll("[.!?]+$", "");
    }

    private static String lastFenced(String text) {
        Matcher m = FENCED.matcher(text == null ? "" : text);
        String last = "";
        while (m.find()) {
            last = m.group(2);
        }
        return last;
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
