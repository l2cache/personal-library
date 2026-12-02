package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.conversation.Intent;
import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.personallibrary.shared.SafeText;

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
 *   <li>{@code answer/repair}: the draft without the flagged sentences (except those that contain {@code KEEPME});
 *       {@code REPAIRECHO} in the question appends what the repair was given besides the draft (the note of the intent
 *       the language directive and the data blocks such as the problem), so that a test sees it.</li>
 *   <li>{@code answer/claim-support}: a sentence is substantive when it has at least four words and does not end with a
 *       question mark or a colon; it is not supported when it contains {@code UNSUPPORTED}; a sentence the answer
 *       marked as application states a fact about the books when it contains {@code BOOKFACT}.</li>
 *   <li>{@code answer/apply}: after the book sentences one application sentence in {@code <app>} tags;
 *       {@code APPBOOK} in the question adds a marked sentence that says something about the books.</li>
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

    /** "In summary, according to ..." for the first two passages; {@code PREAMBLE} in the question opens with "Using only the passages available,". */
    @Bean
    StubResponder summarizeStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return Intent.SUMMARIZE.promptId();
            }

            @Override
            public String respond(Request request) {
                String text = answer(request.variables(), "In summary, according to ");
                return text(request.variables().get("question")).contains("PREAMBLE")
                        ? "Using only the passages available, " + text : text;
            }
        };
    }

    /** The explanation names the language it is written in, so that a test sees what the prompt was given. */
    @Bean
    StubResponder translateExplainStubResponder() {
        return responder(Intent.TRANSLATE_EXPLAIN.promptId(),
                v -> "[" + text(v.get("language")) + "] In plain words, according to ");
    }

    /** The answer names the problem it was given. */
    @Bean
    StubResponder applyStubResponder() {
        return responder(Intent.APPLY.promptId(), v -> "For the problem \"" + firstWords(text(v.get("problem")), 6)
                + "\", according to ");
    }

    /**
     * {@code answer/research}: the stub plays the model with tools: it reads the outline of the books, searches for the
     * question, reads the first section of the outline and answers with the first two passages the tools returned. {@code
     * RESEARCHLOOP} in the question makes it ask for the outline more often than the call budget allows. {@code
     * RESEARCHOUT} in the question also asks for a book and a section that are not in the scope; the tools refuse them,
     * and the answer says how many of the three refused calls it saw.
     */
    @Bean
    StubResponder researchStubResponder() {
        return new StubResponder() {
            @Override
            public String promptId() {
                return Intent.RESEARCH.promptId();
            }

            @Override
            public String respond(Request request) {
                String question = text(request.variables().get("question"));
                Map<String, com.personallibrary.model.GenerationTool> tools = new LinkedHashMap<>();
                request.tools().forEach(t -> tools.put(t.name(), t));
                if (tools.isEmpty()) {
                    return "No tools were offered.";
                }
                String outline = tools.get("get_outline").handler().apply("{}");
                if (question.contains("RESEARCHLOOP")) {
                    for (int i = 0; i < ResearchTools.MAX_TOOL_CALLS + 6; i++) { // more calls than the budget allows
                        tools.get("get_outline").handler().apply("{}");
                    }
                }
                String refused = "";
                if (question.contains("RESEARCHOUT")) {
                    refused = tools.get("search_passages").handler().apply("{\"query\":\"x\",\"book\":\"B999\"}") + "\n"
                            + tools.get("get_outline").handler().apply("{\"book\":\"B999\"}") + "\n"
                            + tools.get("read_passage").handler().apply("{\"section\":\"S999\"}");
                }
                String found = tools.get("search_passages").handler().apply("{\"query\":" + quote(question) + "}");
                String sections = outline.contains("B1") ? tools.get("get_outline").handler().apply("{\"book\":\"B1\"}")
                        : outline;
                Matcher section = Pattern.compile("\\b(S\\d+)\\b").matcher(sections);
                String read = section.find() ? tools.get("read_passage").handler().apply("{\"section\":\""
                        + section.group(1) + "\"}") : "";
                List<String> sentences = new ArrayList<>();
                Matcher passage = Pattern.compile("\\[(P\\d+)\\] ([^\\n]*)\\n([^\\n]*)").matcher(found + "\n" + read);
                java.util.Set<String> cited = new java.util.LinkedHashSet<>();
                while (passage.find() && cited.size() < 2) {
                    if (cited.add(passage.group(1))) {
                        sentences.add("Researching it, the books say: " + firstSentence(passage.group(3)) + " ["
                                + passage.group(1) + "].");
                    }
                }
                if (sentences.isEmpty()) {
                    sentences.add("The selected sources do not address this question.");
                }
                if (question.contains("RESEARCHOUT")) {
                    long rejected = refused.lines().filter(l -> l.startsWith("Error")).count();
                    sentences.add("Requests outside the scope that were refused: " + rejected + " ["
                            + (cited.isEmpty() ? "P1" : cited.iterator().next()) + "].");
                }
                return String.join(" ", sentences);
            }
        };
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    private static String firstWords(String text, int words) {
        String[] parts = text.strip().split("\\s+");
        return String.join(" ", java.util.Arrays.copyOf(parts, Math.min(words, parts.length)));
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
                if (asked.contains("REPAIRECHO")) {
                    StringBuilder seen = new StringBuilder(" Repair saw: ");
                    seen.append(text(request.variables().get("intentNote")).replace("\n", " ").replace('<', '(')
                            .replace('>', ')').replace('.', ';'));
                    seen.append(" | answerLanguage = ").append(text(request.variables().get("answerLanguage"))
                            .replace('.', ';'));
                    for (Object block : list(request.variables().get("context"))) {
                        seen.append(" | ").append(text(map(block).get("name"))).append(" = ")
                                .append(text(map(block).get("text")));
                    }
                    draft = draft + seen + " [P1].";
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
                    String sentence = firstFenced(question.text());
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
                    if (question.key().startsWith(StrictModeCheck.BOOK_FACT + "#")) {
                        verdicts.put(question.key(), StubDecider.yes(sentence.contains("BOOKFACT") ? 0.90 : 0.10));
                    } else if (question.key().startsWith(StrictModeCheck.SUBSTANTIVE + "#")) {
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

    /**
     * {@code answer/route-intent}: the intent is chosen by words of the question: "summar" (SUMMARIZE), "translate"
     * (TRANSLATE_EXPLAIN), "apply" or "my problem" (APPLY), "research" or "investigate" (RESEARCH), otherwise ANSWER; only
     * among the options the scope allows. {@code ROUTELOW} gives the choice a confidence below the threshold, {@code
     * ROUTEFAIL} makes the decision refuse.
     */
    @Bean
    StubDecider routeIntentStubDecider() {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return IntentRouter.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                String asked = lastFenced(request.state());
                String lower = asked.toLowerCase(java.util.Locale.ROOT);
                String wanted = lower.contains("compar") ? "COMPARE" : lower.contains("summar") ? "SUMMARIZE" : lower.contains("translate") ? "TRANSLATE_EXPLAIN"
                        : lower.contains("apply") || lower.contains("my problem") ? "APPLY"
                        : lower.contains("research") || lower.contains("investigate") ? "RESEARCH" : "ANSWER";
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    if (asked.contains("ROUTEFAIL")) {
                        verdicts.put(question.key(), StubDecider.refuse("the stub refuses to route this question"));
                        continue;
                    }
                    String option = question.options().contains(wanted) ? wanted : "ANSWER";
                    verdicts.put(question.key(), StubDecider.choose(question.options(), option,
                            asked.contains("ROUTELOW") ? 0.35 : 0.92));
                }
                return verdicts;
            }
        };
    }

    private static StubResponder responder(String id, boolean explain) {
        return responder(id, v -> explain ? "In plain words, according to " : "According to ");
    }

    /** @param lead what a sentence about a passage starts with, from the variables of the request */
    private static StubResponder responder(String id,
            java.util.function.Function<Map<String, Object>, String> lead) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return id;
            }

            @Override
            public String respond(Request request) {
                return answer(request.variables(), lead.apply(request.variables()));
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
        return answer(variables, explain ? "In plain words, according to " : "According to ");
    }

    static String answer(Map<String, Object> variables, String lead) {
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
                sentences.add(lead + text(passage.get("title"))
                        + ", " + firstSentence(text(passage.get("text"))) + " [" + text(passage.get("label")) + "].");
            }
            if ("LIBRARY_FIRST".equals(mode)) {
                sentences.add("<gk>Beyond the books, a general remark applies.</gk>");
            }
            if (variables.containsKey("problem")) {
                sentences.add("<app>For your problem, this idea would carry over to your own case.</app>");
                if (question.contains("APPBOOK")) {
                    sentences.add("<app>The book says BOOKFACT that every aggregate must stay small.</app>");
                }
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
            sentence = SafeText.cut(sentence, 220).stripTrailing();
        }
        return sentence.replaceAll("[.!?]+$", "");
    }

    /** The first fenced block of a question: the sentence (a later block is the context it is read in). */
    private static String firstFenced(String text) {
        Matcher m = FENCED.matcher(text == null ? "" : text);
        return m.find() ? m.group(2) : "";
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
