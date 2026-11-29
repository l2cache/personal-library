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
 *       a flagged sentence, {@code MARKERS} adds a group {@code [P1, P2]} and a label that does not exist, {@code META} adds two uncited
 *       remarks (how the question was read, what the passages do not say) that are not claims. {@code GENFAIL} makes
 *       the answer call fail in general mode only, so one question can complete in one mode and fail in another.</li>
 *   <li>{@code UNMARKED} adds a sentence that states something and names no passage, {@code SLOWCHECK} adds a cited
 *       sentence the claim check takes a moment to judge (a silent phase for the keep-alive test), {@code MANY} adds
 *       130 cited sentences (more than the claim check takes), {@code REPAIRFAIL} makes the repair call fail and
 *       {@code RECHECKFAIL} makes the repaired answer contain a sentence whose check fails. With
 *       {@code weakEvidence} a strict answer says that the passages establish no answer.</li>
 *   <li>{@code answer/condense-question}: the last question of the owner in the history followed by the new question;
 *       {@code CONDENSEFAIL} in the question makes the call fail.</li>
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
    StubResponder condenseStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return QueryCondenser.PROMPT;
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                if (question.contains("CONDENSEFAIL")) {
                    throw new com.personallibrary.model.ModelException(org.springframework.http.HttpStatus.BAD_REQUEST,
                            "MODEL_REQUEST_REJECTED", "The stub refuses to condense this question");
                }
                String last = "";
                for (Object turn : list(request.variables().get("history"))) {
                    Map<?, ?> t = map(turn);
                    if ("the owner's question".equals(text(t.get("role")))) {
                        last = text(t.get("text"));
                    }
                }
                return last.isBlank() ? question : last + " " + question;
            }
        };
    }

    /** A title is "About: " and the first six words of the question, so a test can tell it from the question itself. */
    @Bean
    StubResponder titleStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return ConversationTitler.PROMPT;
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                if (question.contains("TITLEFAIL")) {
                    throw new com.personallibrary.model.ModelException(org.springframework.http.HttpStatus.BAD_REQUEST,
                            "MODEL_REQUEST_REJECTED", "The stub refuses to title this conversation");
                }
                if (question.contains("TITLEHOLD")) {
                    StubTitleGate.pass();
                }
                String[] words = question.strip().split("\s+");
                return "About: " + String.join(" ", java.util.Arrays.copyOf(words, Math.min(6, words.length)));
            }
        };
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
                String asked = text(request.variables().get("question"));
                if (asked.contains("REPAIRFAIL")) {
                    throw new com.personallibrary.model.ModelException(org.springframework.http.HttpStatus.BAD_REQUEST,
                            "MODEL_REQUEST_REJECTED", "The stub refuses to repair this answer");
                }
                String draft = text(request.variables().get("draft"));
                for (Object flagged : list(request.variables().get("flagged"))) {
                    String sentence = text(map(flagged).get("sentence"));
                    if (!sentence.isBlank() && !sentence.contains("KEEPME")) {
                        draft = draft.replace(sentence, "");
                    }
                }
                if (asked.contains("RECHECKFAIL")) {
                    draft = draft + " The repaired text mentions RECHECKFAIL in a claim about the subject [P1].";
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
                    if (sentence.contains("RECHECKFAIL")) {
                        throw new com.personallibrary.model.ModelException(
                                org.springframework.http.HttpStatus.BAD_REQUEST, "MODEL_REQUEST_REJECTED",
                                "The stub refuses to judge this sentence");
                    }
                    if (sentence.contains("SLOWCHECK")) {
                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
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
        if (question.contains("GENFAIL") && "GENERAL".equals(mode)) {
            throw new com.personallibrary.model.ModelException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "MODEL_REQUEST_REJECTED", "The stub refuses to answer in general mode");
        }
        List<?> passages = list(variables.get("passages"));
        boolean strict = "STRICT_LIBRARY".equals(mode);
        if (strict && Boolean.TRUE.equals(variables.get("weakEvidence"))) {
            return "The selected sources do not address this question: the passages found establish no answer, and the "
                    + "evidence ends there.";
        }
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
            if (question.contains("UNMARKED")) {
                sentences.add("A plain statement about the subject matter that names no source at all.");
            }
            if (question.contains("SLOWCHECK")) {
                sentences.add("This slow claim is SLOWCHECK in the check [" + text(map(passages.get(0)).get("label"))
                        + "].");
            }
            if (question.contains("MANY")) {
                for (int i = 1; i <= 130; i++) {
                    sentences.add("Claim number " + i + " holds about the subject matter [P1].");
                }
            }
            if (question.contains("META")) {
                sentences.add("I\u2019m reading your question as one about the aggregate root.");
                sentences.add("The passages don\u2019t say whether roots can be nested.");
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
