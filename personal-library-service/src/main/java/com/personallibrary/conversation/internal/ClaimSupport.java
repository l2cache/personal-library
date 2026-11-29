package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.conversation.UnsupportedClaim;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * The strict-mode claim check: puts the sentences of an answer to the decision {@code answer/claim-support} (state: the
 * labelled passages) and reads the verdicts with {@link StrictModeCheck}. The decision runs with the interactive retry
 * profile: someone is waiting for the answer. A decision that cannot run at all (vendor unavailable, key rejected) is
 * reported as unavailable, never as "nothing is wrong".
 */
@Component
class ClaimSupport {

    static final String DECISION = "answer/claim-support";
    /** Most sentences put to the decision for one answer (two questions each). */
    static final int MAX_SENTENCES = 120;
    /**
     * Characters of passage text in the state: about 30,000 estimated tokens, which leaves room for the questions inside
     * the vendor's request limit. With the default of ten passages the whole text the answer saw fits.
     */
    static final int STATE_CHARS = 90_000;
    /**
     * The longest passage text the check is given: exactly what the answer was given ({@link AnswerComposer#PASSAGE_PROMPT_CHARS}).
     * A check that sees less than the answer saw would flag true claims from the part it was not given.
     */
    static final int PASSAGE_CHARS = AnswerComposer.PASSAGE_PROMPT_CHARS;

    /**
     * @param ran       the decision was asked
     * @param checked   sentences put to it
     * @param flagged   the flagged sentences as claims of the answer
     * @param unchecked sentences without a usable verdict
     * @param reason    why the check could not run
     * @param callIds   the decision's {@code llm_call} rows
     * @param applied   sentences the answer marked as application to the owner's problem that the check passed as such
     */
    record Result(boolean ran, int checked, List<UnsupportedClaim> flagged, int unchecked, String reason,
            List<UUID> callIds, int applied) {
        static Result unavailable(String reason) {
            return new Result(false, 0, List.of(), 0, reason, List.of(), 0);
        }
    }

    private final ClassificationGateway classification;

    ClaimSupport(ClassificationGateway classification) {
        this.classification = classification;
    }

    /** @param passages the labelled passages as the model was given them */
    Result check(ParsedAnswer answer, List<Map<String, Object>> passages, CallContext context) {
        List<StrictModeCheck.Item> items = new ArrayList<>();
        List<Map<String, Object>> sentences = new ArrayList<>();
        List<Map<String, Object>> applications = new ArrayList<>();
        int beyondLimit = 0;
        ParsedAnswer.AnswerSentence previous = null;
        for (ParsedAnswer.AnswerSentence s : answer.sentences()) {
            ParsedAnswer.AnswerSentence before = previous;
            previous = s;
            if (s.generalKnowledge() || s.claim().isBlank() || !Sentences.hasLetters(s.claim())) {
                continue;
            }
            if (s.labels().isEmpty() && !s.applied() && NonClaims.isNonClaim(s.claim())) {
                continue; // a heading, a lead-in, a remark on how the question was read or on what the sources lack
            }
            if (items.size() >= MAX_SENTENCES) {
                beyondLimit++;
                continue;
            }
            StrictModeCheck.Item item = new StrictModeCheck.Item(s.index(), s.claim(), s.labels(), s.applied());
            items.add(item);
            if (s.applied()) {
                applications.add(Map.of("key", item.key(), "text", s.claim()));
            }
            sentences.add(Map.of("key", item.key(), "text", s.claim(),
                    "cited", s.labels().isEmpty() ? "none" : String.join(", ", s.labels()),
                    "context", sameLine(answer.text(), before, s)));
        }
        if (items.isEmpty()) {
            return new Result(true, 0, List.of(), beyondLimit, limitNote(beyondLimit), List.of(), 0);
        }
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        DecisionCall call = DecisionCall.of(DECISION,
                Map.of("boundary", boundary, "passages", budget(passages), "sentences", sentences,
                        "applications", applications), context)
                .withPriority(DecisionPriority.INTERACTIVE);
        int shortened = shortened(passages);
        DecisionOutcome outcome;
        try {
            outcome = classification.decide(call);
        } catch (ModelException e) {
            if (e.code() != null && e.code().startsWith("PROMPT_")) {
                throw e; // the decision file is wrong: a bug, not an outage
            }
            return Result.unavailable(e.code() + ": " + e.getMessage());
        }
        StrictModeCheck.Verdict verdict = StrictModeCheck.evaluate(items, outcome);
        List<UnsupportedClaim> flagged = new ArrayList<>();
        for (StrictModeCheck.Flag flag : verdict.flagged()) {
            ParsedAnswer.AnswerSentence s = answer.sentences().get(flag.sentence());
            flagged.add(new UnsupportedClaim(s.text(), s.labels(), flag.reason(), flag.probability()));
        }
        return new Result(true, items.size(), flagged, verdict.unchecked().size() + beyondLimit,
                note(beyondLimit, shortened), outcome.callIds(), verdict.applied());
    }

    /**
     * An item of a structured answer (a comparison) and the labels it cites.
     *
     * @param id the item's own id; it is the item key of the decision
     */
    record ClaimItem(String id, String text, List<String> labels) {
    }

    /**
     * @param ran         the decision was asked
     * @param checked     items put to it
     * @param unsupported item id to the probability that the cited passages support it, for the items the check doubts
     *                    (an item without labels has probability null)
     * @param unchecked   ids of the items without a usable verdict, or beyond the limit
     * @param reason      why the check could not run, or what it shortened or left out
     */
    record ItemResult(boolean ran, int checked, Map<String, Double> unsupported, List<String> unchecked, String reason) {
        static ItemResult unavailable(String reason) {
            return new ItemResult(false, 0, Map.of(), List.of(), reason);
        }
    }

    /**
     * The claim check of structured items: every item is a claim by construction, so only the question {@code supported} is
     * asked, for each item against the passages it cites and nothing else. {@code passages} are the labelled passages as the
     * model was given them. An item that cites nothing is doubted without a question.
     */
    ItemResult checkItems(List<ClaimItem> items, List<Map<String, Object>> passages, CallContext context) {
        List<ClaimItem> asked = items.stream().filter(i -> !i.labels().isEmpty()).limit(MAX_SENTENCES).toList();
        Map<String, Double> unsupported = new java.util.LinkedHashMap<>();
        List<String> unchecked = new ArrayList<>();
        items.stream().filter(i -> i.labels().isEmpty()).forEach(i -> unsupported.put(i.id(), null));
        items.stream().filter(i -> !i.labels().isEmpty()).skip(MAX_SENTENCES).forEach(i -> unchecked.add(i.id()));
        if (asked.isEmpty()) {
            return new ItemResult(true, 0, unsupported, unchecked, limitNote(unchecked.size()));
        }
        List<Map<String, Object>> sentences = new ArrayList<>();
        for (ClaimItem item : asked) {
            sentences.add(Map.of("key", item.id(), "text", item.text(), "cited", String.join(", ", item.labels()),
                    "context", "none"));
        }
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        DecisionCall call = DecisionCall.of(DECISION, Map.of("boundary", boundary, "passages", budget(passages),
                "sentences", sentences, "applications", List.<Map<String, Object>>of()), context)
                .withPriority(DecisionPriority.INTERACTIVE);
        DecisionOutcome outcome;
        try {
            outcome = classification.decide(call);
        } catch (ModelException e) {
            if (e.code() != null && e.code().startsWith("PROMPT_")) {
                throw e;
            }
            return ItemResult.unavailable(e.code() + ": " + e.getMessage());
        }
        for (ClaimItem item : asked) {
            var answer = outcome.answer(StrictModeCheck.SUPPORTED, item.id());
            if (!answer.isUsable()) {
                unchecked.add(item.id());
            } else if (!answer.accepted()) {
                unsupported.put(item.id(), answer instanceof com.personallibrary.model.DecisionAnswer.YesNo yes
                        ? yes.probability() : null);
            }
        }
        return new ItemResult(true, asked.size(), unsupported, unchecked, note(unchecked.size() - countUnusable(outcome, asked),
                shortened(passages)));
    }

    private static int countUnusable(DecisionOutcome outcome, List<ClaimItem> asked) {
        return (int) asked.stream().filter(i -> !outcome.answer(StrictModeCheck.SUPPORTED, i.id()).isUsable()).count();
    }

    private static String limitNote(int beyondLimit) {
        return beyondLimit == 0 ? null : beyondLimit + " sentences beyond the limit of " + MAX_SENTENCES
                + " were not checked";
    }

    private static String note(int beyondLimit, int shortened) {
        String limit = limitNote(beyondLimit);
        String cut = shortened == 0 ? null : shortened + " passages were shortened for the check (too many passages for "
                + "one request): a claim from the part that was cut can be flagged although the passage states it";
        return limit == null ? cut : cut == null ? limit : limit + "; " + cut;
    }

    /**
     * The sentence before {@code s} when it is in the same line (paragraph or list item): the check reads "the same
     * call" or "this" in the light of it. "none" when {@code s} starts a line. The sentence is context only; it is not
     * cited for {@code s}.
     */
    private static String sameLine(String text, ParsedAnswer.AnswerSentence before, ParsedAnswer.AnswerSentence s) {
        if (before == null || before.claim().isBlank() || before.end() > s.start()
                || text.substring(before.end(), s.start()).indexOf('\n') >= 0) {
            return "none";
        }
        return Texts.cut(before.claim(), 400);
    }

    /**
     * The longest text any passage keeps so that the passages together stay within {@link #STATE_CHARS}: passages shorter
     * than the cap are kept whole and the longest ones share what is left. No cut at all when everything fits.
     */
    static int cap(List<Map<String, Object>> passages) {
        List<Integer> lengths = passages.stream().map(p -> Math.min(PASSAGE_CHARS, String.valueOf(p.get("text")).length()))
                .sorted().toList();
        int left = STATE_CHARS;
        for (int i = 0; i < lengths.size(); i++) {
            int fair = left / (lengths.size() - i);
            if (lengths.get(i) > fair) {
                return fair;
            }
            left -= lengths.get(i);
        }
        return PASSAGE_CHARS;
    }

    /** How many passages the budget cuts shorter than the answer saw them. */
    private static int shortened(List<Map<String, Object>> passages) {
        int each = cap(passages);
        return (int) passages.stream().filter(p -> String.valueOf(p.get("text")).length() > each).count();
    }

    /** The passages of the state, each cut so that together they stay within the state budget. */
    private static List<Map<String, Object>> budget(List<Map<String, Object>> passages) {
        int each = cap(passages);
        List<Map<String, Object>> state = new ArrayList<>();
        for (Map<String, Object> p : passages) {
            String text = String.valueOf(p.get("text"));
            state.add(Map.of("label", p.get("label"), "heading", p.get("header"),
                    "text", Texts.cut(text, each)));
        }
        return state;
    }
}
