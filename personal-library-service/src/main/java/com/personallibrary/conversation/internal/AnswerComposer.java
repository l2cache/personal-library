package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.conversation.AnswerReport;
import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.ConversationSettings;
import com.personallibrary.conversation.GroundingMode;
import com.personallibrary.conversation.Intent;
import com.personallibrary.conversation.Message;
import com.personallibrary.conversation.UnsupportedClaim;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * The pure and near-pure parts of answering, kept apart from the orchestration of {@code AnswerService}: which retrieval
 * settings a question runs with, the labelled passages and the variables of the prompts, the history of the conversation,
 * reading the answer, the claim check and the citations.
 */
@Component
public class AnswerComposer {

    /** Passages longer than this are cut in the prompt; the citation still points at the whole passage. */
    static final int PASSAGE_PROMPT_CHARS = 6000;
    static final int HISTORY_MESSAGES = 6;
    static final int HISTORY_CHARS = 2000;
    static final int TITLE_CHARS = 80;
    private static final String SEPARATOR = " › ";

    /**
     * A passage with the label the answer cites it by.
     *
     * @param shownChars how much of the passage's own text the model was shown: at most this many characters. The claim
     *                   check judges a claim against exactly that text, so it never sees more than the model read.
     */
    public record Labelled(String label, FoundPassage passage, int shownChars) {
        public Labelled(String label, FoundPassage passage) {
            this(label, passage, PASSAGE_PROMPT_CHARS);
        }

        /** The text of the passage the model was shown. */
        String shownText() {
            return Texts.cut(CitationBuilder.coreText(passage), shownChars);
        }
    }

    /** The outcome of the claim check. */
    public record CheckResult(boolean ran, int checked, List<UnsupportedClaim> flagged, int unchecked, String reason,
            int applied) {
    }

    /** An answer after the claim check and the repair pass. */
    public record Checked(ParsedAnswer answer, List<UnsupportedClaim> unsupported, AnswerReport.Support support) {
    }

    private final PromptRepository prompts;
    private final ClaimSupport claims;
    private final CitationBuilder citations;

    AnswerComposer(PromptRepository prompts, ClaimSupport claims, CitationBuilder citations) {
        this.prompts = prompts;
        this.claims = claims;
        this.citations = citations;
    }

    /**
     * The retrieval settings a question runs with: the conversation's, with the relevance filter on or off as the settings
     * say (on in strict grounding by default) and never fewer than three passages kept by it.
     */
    public static RetrievalSettings retrieval(ConversationSettings settings) {
        RetrievalSettings base = settings.retrieval() == null ? RetrievalSettings.defaults() : settings.retrieval();
        RetrievalSettings.Relevance r = base.relevance();
        RetrievalSettings.Relevance relevance = new RetrievalSettings.Relevance(settings.relevanceEnabled(),
                r.threshold(), r.vendor(), r.maxCandidates(), Math.max(3, r.minKept()));
        return new RetrievalSettings(base.version(), base.mode(), base.limit(), base.candidates(), base.vectorWeight(),
                base.textWeight(), base.rrfK(), base.diversify(), base.perBookMin(), base.perBookMax(),
                base.neighbours(), base.maxMergedChunks(), base.includeBibliography(), base.includePublisherMatter(),
                base.perBookFloor(), relevance, base.rewriteQuery(), base.rerank());
    }

    /** The conversation's title when it has none: the first question, cut at a word. */
    public static String titleOf(String question) {
        String flat = question.strip().replaceAll("\\s+", " ");
        if (flat.length() <= TITLE_CHARS) {
            return flat;
        }
        int space = flat.lastIndexOf(' ', TITLE_CHARS);
        return Texts.cut(flat, space > TITLE_CHARS / 2 ? space : TITLE_CHARS).stripTrailing() + "…";
    }

    /** The versions of the prompt files a question uses. */
    public Map<String, Integer> promptVersions(Intent intent, ConversationSettings settings, boolean followUp) {
        Map<String, Integer> versions = new LinkedHashMap<>();
        for (String id : List.of(intent.promptId(), settings.grounding().promptId())) {
            versions.put(id, prompts.get(id).version());
        }
        if (followUp) {
            versions.put(QueryCondenser.PROMPT, prompts.get(QueryCondenser.PROMPT).version());
        }
        boolean compare = intent == Intent.COMPARE;
        if (settings.grounding() == GroundingMode.STRICT_LIBRARY) {
            for (String id : List.of("answer/claim-support", compare ? "answer/repair-comparison" : "answer/repair")) {
                versions.put(id, prompts.get(id).version());
            }
        }
        if (compare) {
            versions.put("knowledge/position-stance", prompts.get("knowledge/position-stance").version());
        }
        if (settings.relevanceEnabled()) {
            versions.put("answer/passage-relevance", prompts.get("answer/passage-relevance").version());
        }
        return versions;
    }

    /**
     * The earlier turns on the path from the root to {@code parentId}, oldest first, at most the last
     * {@value #HISTORY_MESSAGES} complete messages: a question as asked, an answer without markers and tags.
     */
    public List<Map<String, Object>> history(List<Message> all, UUID parentId) {
        Map<UUID, Message> byId = new LinkedHashMap<>();
        all.forEach(m -> byId.put(m.id(), m));
        List<Message> path = new ArrayList<>();
        for (Message m = parentId == null ? null : byId.get(parentId); m != null;
                m = m.parentId() == null ? null : byId.get(m.parentId())) {
            if (m.status() == Message.Status.COMPLETE && !m.content().isBlank()) {
                path.add(0, m);
            }
        }
        List<Message> last = path.size() > HISTORY_MESSAGES ? path.subList(path.size() - HISTORY_MESSAGES, path.size())
                : path;
        List<Map<String, Object>> turns = new ArrayList<>();
        for (Message m : last) {
            String text = m.role() == Message.Role.USER ? m.content() : CitationMarkerParser.claim(m.content());
            turns.add(Map.of("role", m.role() == Message.Role.USER ? "the owner's question" : "your answer",
                    "text", Texts.cut(text, HISTORY_CHARS)));
        }
        return turns;
    }

    /** {@code P1} to {@code Pn} in the order the retrieval returned them. */
    public List<Labelled> label(List<FoundPassage> found) {
        List<Labelled> labelled = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            labelled.add(new Labelled("P" + (i + 1), found.get(i)));
        }
        return labelled;
    }

    public Map<String, FoundPassage> byLabel(List<Labelled> passages) {
        Map<String, FoundPassage> byLabel = new LinkedHashMap<>();
        passages.forEach(p -> byLabel.put(p.label(), p.passage()));
        return byLabel;
    }

    /** The variables of {@code answer/answer} and {@code answer/explain}. */
    public Map<String, Object> variables(String question, List<Labelled> passages, List<Map<String, Object>> history,
            GroundingMode mode, boolean weakEvidence) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Labelled p : passages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", p.label());
            item.put("title", p.passage().book().title());
            item.put("header", header(p.passage()));
            item.put("text", p.shownText());
            items.add(item);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", "b" + UuidV7.generate().toString().replace("-", "").substring(20));
        variables.put("question", question);
        variables.put("passages", items);
        variables.put("grounding", prompts.get(mode.promptId()).body().strip());
        variables.put("history", history);
        variables.put("mode", mode.name());
        variables.put("weakEvidence", weakEvidence);
        return variables;
    }

    /** One line that says where a passage comes from: book, authors, edition, place and pages. */
    static String header(FoundPassage p) {
        StringBuilder h = new StringBuilder(p.book().title());
        if (!p.book().authors().isEmpty()) {
            h.append(" — ").append(String.join(", ", p.book().authors()));
        }
        if (p.book().edition() != null) {
            h.append(" (").append(p.book().edition()).append(')');
        }
        h.append("; ").append(p.place().headingPath().replace(" > ", SEPARATOR)).append("; ");
        if (p.printedPageStart() != null) {
            h.append(p.printedPageEnd() != null && !p.printedPageEnd().equals(p.printedPageStart()) ? "pp. " : "p. ")
                    .append(p.printedPageStart());
            if (p.printedPageEnd() != null && !p.printedPageEnd().equals(p.printedPageStart())) {
                h.append('–').append(p.printedPageEnd());
            }
            h.append(" · ");
        }
        h.append(p.pdfPageEnd() > p.pdfPageStart() ? "PDF pp. " + p.pdfPageStart() + "–" + p.pdfPageEnd()
                : "PDF p. " + p.pdfPageStart());
        return h.toString();
    }

    public ParsedAnswer parse(String raw, Set<String> labels, GroundingMode mode) {
        return parse(raw, labels, mode, false);
    }

    /** @param allowApplication the intent applies the books to a problem: {@code <app>} spans are kept ({@link Intent#APPLY}) */
    public ParsedAnswer parse(String raw, Set<String> labels, GroundingMode mode, boolean allowApplication) {
        return CitationMarkerParser.parse(raw, labels, mode.allowsGeneralKnowledge(), allowApplication);
    }

    /**
     * The sentences of a library-first or general answer that state something and name no passage without being marked as
     * general knowledge: the answer does not say where they come from. No model is asked; strict answers have the claim
     * check instead.
     */
    public static List<AnswerReport.UnsourcedSentence> unsourced(ParsedAnswer answer, GroundingMode mode) {
        if (mode == GroundingMode.STRICT_LIBRARY) {
            return List.of();
        }
        Set<Integer> cited = new java.util.HashSet<>();
        answer.markers().forEach(m -> cited.add(m.sentence()));
        for (ParsedAnswer.AnswerSentence s : answer.sentences()) {
            if (s.claim().isBlank() && !s.labels().isEmpty()) {
                cited.add(s.index() - 1); // a marker on a line of its own cites the sentence before it
            }
        }
        List<AnswerReport.UnsourcedSentence> found = new ArrayList<>();
        for (ParsedAnswer.AnswerSentence s : answer.sentences()) {
            if (!s.generalKnowledge() && !s.applied() && s.labels().isEmpty() && !cited.contains(s.index()) && states(s.claim())) {
                found.add(new AnswerReport.UnsourcedSentence(s.start(), s.end(), s.text()));
            }
        }
        return found;
    }

    /** A sentence that states something: at least four words, not a heading, a question or an introduction. */
    static boolean states(String claim) {
        String c = claim.strip();
        if (c.startsWith("#") || c.endsWith("?") || c.endsWith(":")) {
            return false;
        }
        int words = 0;
        for (String token : c.split("\\s+")) {
            if (Sentences.hasLetters(token)) {
                words++;
            }
        }
        return words >= 4;
    }

    /** What a strict answer says when nothing was found to answer from. */
    public static ParsedAnswer nothingFound(AnswerReport report) {
        String text = "The selected sources contain nothing that bears on this question, so there is no answer to give "
                + "from them.";
        if (!report.booksWithoutEvidence().isEmpty()) {
            text += " No relevant passage was found in: " + String.join("; ", report.booksWithoutEvidence().stream()
                    .map(b -> b.title()).toList()) + ".";
        }
        return CitationMarkerParser.parse(text, Set.of(), false);
    }

    /** Puts the sentences of the answer to the claim check; {@code variables} are those the answer was generated with. */
    public CheckResult check(ParsedAnswer answer, Map<String, Object> variables, CallContext context) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> passages = (List<Map<String, Object>>) variables.get("passages");
        ClaimSupport.Result result = claims.check(answer, passages, context);
        return new CheckResult(result.ran(), result.checked(), result.flagged(), result.unchecked(), result.reason(),
                result.applied());
    }

    /**
     * The variables of {@code answer/repair}: those of the answer, the draft and the flagged sentences, and what the
     * intent of the answer needs to be kept: a note on the kind of answer and, as data, the problem of an application, the
     * language of an explanation, what a summary is of and which parts of it could not be summarised.
     */
    public Map<String, Object> repairVariables(Map<String, Object> variables, ParsedAnswer draft,
            List<UnsupportedClaim> flagged, Intent intent) {
        Map<String, Object> repair = new LinkedHashMap<>();
        for (String key : List.of("boundary", "question", "passages", "grounding", "mode", "weakEvidence")) {
            repair.put(key, variables.get(key));
        }
        // an explanation names its language; every other answer was given the directive the draft was written under
        repair.put("answerLanguage", variables.get("answerLanguage") != null ? variables.get("answerLanguage")
                : variables.get("language") != null ? "Write the answer in " + variables.get("language") + "."
                : QuestionLanguage.directive(null));
        repair.put("intentNote", repairNote(intent, Boolean.TRUE.equals(variables.get("sampled"))));
        List<Map<String, Object>> context = new ArrayList<>();
        addContext(context, "The owner's problem", variables.get("problem"));
        addContext(context, "What is summarised", variables.get("target"));
        if (variables.get("gaps") instanceof List<?> gaps && !gaps.isEmpty()) {
            addContext(context, "Parts that could not be summarised", String.join("; ", gaps.stream()
                    .map(g -> g instanceof Map<?, ?> m ? String.valueOf(m.get("title")) : String.valueOf(g)).toList()));
        }
        repair.put("context", context);
        repair.put("draft", draft.text());
        repair.put("flagged", flagged.stream()
                .map(c -> Map.<String, Object>of("sentence", c.sentence(), "reason", c.reason())).toList());
        return repair;
    }

    private static void addContext(List<Map<String, Object>> context, String name, Object value) {
        if (value != null && !String.valueOf(value).isBlank()) {
            context.add(Map.of("name", name, "text", String.valueOf(value)));
        }
    }

    /** What a corrected answer of this intent must stay: the repair is told so, as the answer's own prompt told the model. */
    static String repairNote(Intent intent, boolean sampled) {
        return switch (intent) {
            case ANSWER -> "";
            case EXPLAIN -> "The answer explains the subject in plain language for a reader new to it; keep that register.";
            case SUMMARIZE -> "The answer summarises the part of the book named below for the owner. Keep it a summary of that"
                    + " whole part, in the order of the text, and keep every sentence that was not flagged."
                    + (sampled ? " The part has no stored summary and the passages are a sample of it: keep saying so." : "");
            case TRANSLATE_EXPLAIN -> "The answer explains the passages in the language named below. Write the corrected"
                    + " answer in that language; the labels stay as they are.";
            case APPLY -> "The answer applies the books to the owner's problem named below. Keep it an application of the"
                    + " books to that problem: what the books state, with labels, and what it means for the problem."
                    + " The sentences about the problem are wrapped in <app>...</app>; they need no label. Keep them and"
                    + " their tags, and keep the answer about the problem. A sentence inside <app> must not state what the"
                    + " books say: if it does, move that statement into a sentence of its own with its label, outside <app>.";
            case RESEARCH -> "The answer is the result of a research with tools; the passages are those the tools returned."
                    + " Keep every statement about the books tied to the labels of the passages that show it.";
            case COMPARE -> "The answer is a comparison of authors; its items are repaired one by one, not as a text.";
        };
    }

    public List<Citation> citations(UUID messageId, ParsedAnswer answer, Map<String, FoundPassage> passages,
            Map<UUID, ExcerptPolicy> policies) {
        return citations.build(messageId, answer, passages, policies);
    }
}
