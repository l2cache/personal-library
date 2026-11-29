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
    /** Characters of passage text in the state: about 24,000 estimated tokens. */
    static final int STATE_CHARS = 70_000;
    static final int PASSAGE_CHARS = 4000;

    /**
     * @param ran       the decision was asked
     * @param checked   sentences put to it
     * @param flagged   the flagged sentences as claims of the answer
     * @param unchecked sentences without a usable verdict
     * @param reason    why the check could not run
     * @param callIds   the decision's {@code llm_call} rows
     */
    record Result(boolean ran, int checked, List<UnsupportedClaim> flagged, int unchecked, String reason,
            List<UUID> callIds) {
        static Result unavailable(String reason) {
            return new Result(false, 0, List.of(), 0, reason, List.of());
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
        int beyondLimit = 0;
        for (ParsedAnswer.AnswerSentence s : answer.sentences()) {
            if (s.generalKnowledge() || s.claim().isBlank() || !Sentences.hasLetters(s.claim())) {
                continue;
            }
            if (s.labels().isEmpty() && NonClaims.isNonClaim(s.claim())) {
                continue; // a heading, a lead-in, a remark on how the question was read or on what the sources lack
            }
            if (items.size() >= MAX_SENTENCES) {
                beyondLimit++;
                continue;
            }
            StrictModeCheck.Item item = new StrictModeCheck.Item(s.index(), s.claim(), s.labels());
            items.add(item);
            sentences.add(Map.of("key", item.key(), "text", s.claim(),
                    "cited", s.labels().isEmpty() ? "none" : String.join(", ", s.labels())));
        }
        if (items.isEmpty()) {
            return new Result(true, 0, List.of(), beyondLimit, limitNote(beyondLimit), List.of());
        }
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        DecisionCall call = DecisionCall.of(DECISION,
                Map.of("boundary", boundary, "passages", budget(passages), "sentences", sentences), context)
                .withPriority(DecisionPriority.INTERACTIVE);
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
        return new Result(true, items.size(), flagged, verdict.unchecked().size() + beyondLimit, limitNote(beyondLimit),
                outcome.callIds());
    }

    private static String limitNote(int beyondLimit) {
        return beyondLimit == 0 ? null : beyondLimit + " sentences beyond the limit of " + MAX_SENTENCES
                + " were not checked";
    }

    /** The passages of the state, each cut so that together they stay within the state budget. */
    private static List<Map<String, Object>> budget(List<Map<String, Object>> passages) {
        int each = Math.min(PASSAGE_CHARS, passages.isEmpty() ? PASSAGE_CHARS : STATE_CHARS / passages.size());
        List<Map<String, Object>> state = new ArrayList<>();
        for (Map<String, Object> p : passages) {
            String text = String.valueOf(p.get("text"));
            state.add(Map.of("label", p.get("label"), "heading", p.get("header"),
                    "text", Texts.cut(text, each)));
        }
        return state;
    }
}
