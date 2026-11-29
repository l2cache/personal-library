package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionOutcome;

/**
 * Turns the answers of the decision {@code answer/claim-support} into the sentences of a strict answer that are flagged.
 * Per sentence the decision answered two yes-no questions: {@code substantive} (does it make a claim about the subject
 * matter?) and {@code supported} (do the passages it cites support it?). Both are accepted by the thresholds of the
 * decision file; this class only combines them:
 *
 * <ul>
 *   <li>not substantive: ignored (headings, transitions, "the sources do not say");</li>
 *   <li>substantive without a citation: flagged {@code UNCITED}, whatever the second question says;</li>
 *   <li>substantive, cited, not supported: flagged {@code UNSUPPORTED};</li>
 *   <li>a sentence the answer marked as application to the owner's problem ({@code <app>}) is put to a third question,
 *       {@code bookfact}: does it state what the books or the passages say? If not, it is an application and counts as
 *       such (never flagged); if so, it is an ordinary claim and goes through the rules above, so a marked sentence
 *       cannot carry a statement about the books that no passage supports;</li>
 *   <li>a sentence for which the decision gave no usable answer (refused or invalid) is neither flagged nor passed: it is
 *       reported as unchecked.</li>
 * </ul>
 */
final class StrictModeCheck {

    static final String SUBSTANTIVE = "substantive";
    static final String SUPPORTED = "supported";
    static final String BOOK_FACT = "bookfact";

    /** A sentence put to the decision; its key is the sentence index. */
    record Item(int sentence, String claim, List<String> labels, boolean applied) {
        Item(int sentence, String claim, List<String> labels) {
            this(sentence, claim, labels, false);
        }

        String key() {
            return Integer.toString(sentence);
        }
    }

    record Flag(int sentence, String reason, Double probability) {
    }

    /**
     * @param unchecked indexes of the sentences without a usable answer
     * @param applied   marked sentences that were judged to be applications and passed
     */
    record Verdict(List<Flag> flagged, List<Integer> unchecked, int applied) {
    }

    private StrictModeCheck() {
    }

    static Verdict evaluate(List<Item> items, DecisionOutcome outcome) {
        List<Flag> flagged = new ArrayList<>();
        List<Integer> unchecked = new ArrayList<>();
        int applied = 0;
        for (Item item : items) {
            if (item.applied()) {
                DecisionAnswer bookFact = outcome.answer(BOOK_FACT, item.key());
                if (!bookFact.isUsable()) {
                    unchecked.add(item.sentence());
                    continue;
                }
                if (!bookFact.accepted()) {
                    applied++;
                    continue;
                }
                if (item.labels().isEmpty()) {
                    flagged.add(new Flag(item.sentence(), "UNCITED", null));
                    continue;
                }
                judgeSupport(item, outcome, flagged, unchecked);
                continue;
            }
            DecisionAnswer substantive = outcome.answer(SUBSTANTIVE, item.key());
            if (!substantive.isUsable()) {
                unchecked.add(item.sentence());
                continue;
            }
            if (!substantive.accepted()) {
                continue;
            }
            if (item.labels().isEmpty()) {
                flagged.add(new Flag(item.sentence(), "UNCITED", null));
                continue;
            }
            judgeSupport(item, outcome, flagged, unchecked);
        }
        return new Verdict(List.copyOf(flagged), List.copyOf(unchecked), applied);
    }

    private static void judgeSupport(Item item, DecisionOutcome outcome, List<Flag> flagged, List<Integer> unchecked) {
        DecisionAnswer supported = outcome.answer(SUPPORTED, item.key());
        if (!supported.isUsable()) {
            unchecked.add(item.sentence());
        } else if (!supported.accepted()) {
            Double probability = supported instanceof DecisionAnswer.YesNo yes ? yes.probability() : null;
            flagged.add(new Flag(item.sentence(), "UNSUPPORTED", probability));
        }
    }
}
