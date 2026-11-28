package com.personallibrary.model;

import java.util.List;
import java.util.Map;

/**
 * The typed answer to one question. {@code accepted} is computed by the gateway from the thresholds of the decision
 * file, so callers branch on it and never on raw numbers.
 *
 * <p>A question that produced no usable answer is explicit and never accepted: {@link Refused} (the vendor declined)
 * or {@link Failed} (the vendor's answer was invalid, or the question could not be asked). {@link #isUsable()}
 * separates answers with numbers from those without, so callers need no pattern matching to tell "no" from "no
 * answer".
 */
public sealed interface DecisionAnswer {

    boolean accepted();

    /** The answer carries probabilities: it is neither {@link Refused} nor {@link Failed}. */
    default boolean isUsable() {
        return !(this instanceof Refused) && !(this instanceof Failed);
    }

    /** The vendor declined to answer this question. */
    default boolean isRefused() {
        return this instanceof Refused;
    }

    /** The question has no usable answer because it could not be asked or the answer was invalid. */
    default boolean isFailed() {
        return this instanceof Failed;
    }

    /** The answer was decided by the gateway without asking the vendor (see {@link Choice#local()}). */
    default boolean isLocal() {
        return this instanceof Choice c && c.local();
    }

    /** Why there is no usable answer, or null when {@link #isUsable()}. */
    default String problem() {
        if (this instanceof Refused r) {
            return "refused: " + r.reason();
        }
        if (this instanceof Failed f) {
            return f.code() + ": " + f.reason();
        }
        return null;
    }

    /** Answer of a {@code yes-no} question: {@code YesNo} or {@link Refused}. */
    sealed interface YesNoAnswer extends DecisionAnswer {
    }

    /** Answer of a {@code choice} question: {@code Choice} or {@link Refused}. */
    sealed interface ChoiceAnswer extends DecisionAnswer {
    }

    /** Answer of a {@code score} question: {@code Score} or {@link Refused}. */
    sealed interface ScoreAnswer extends DecisionAnswer {
    }

    /**
     * @param accepted    {@code probability >= accept-at}
     * @param confidentNo {@code probability <= reject-at}: the vendor is sure of "no"; neither accepted nor
     *                    confident is "unsure"
     */
    record YesNo(double probability, boolean accepted, boolean confidentNo) implements YesNoAnswer {

        public YesNo(double probability, boolean accepted) {
            this(probability, accepted, false);
        }

        /** Alias of {@link #confidentNo()}. */
        public boolean isConfidentNo() {
            return confidentNo;
        }

        /** Neither accepted nor a confident no. */
        public boolean isUnsure() {
            return !accepted && !confidentNo;
        }
    }

    /**
     * @param option        the option with the highest probability
     * @param probabilities option name to probability, in the order of the file
     * @param accepted      {@code confidence >= accept-at} and the option is not the declared abstain option
     * @param abstained     the chosen option is the declared abstain option
     * @param local         the gateway decided without the vendor because fewer than two options were left (the
     *                      sole option, never accepted); {@code confidence} is then 1
     */
    record Choice(String option, double confidence, Map<String, Double> probabilities, boolean accepted,
            boolean abstained, boolean local) implements ChoiceAnswer {

        public Choice(String option, double confidence, Map<String, Double> probabilities, boolean accepted,
                boolean abstained) {
            this(option, confidence, probabilities, accepted, abstained, false);
        }
    }

    /**
     * @param value         probability-weighted level, fractional (levels count from 0)
     * @param nearestLevel  index of the most probable level, counted from 0
     * @param probabilities one probability per level, in the order of the file
     * @param accepted      {@code confidence >= accept-at} and {@code nearestLevel >= min-level} when declared
     */
    record Score(double value, int nearestLevel, String levelLabel, double confidence, List<Double> probabilities,
            boolean accepted) implements ScoreAnswer {
    }

    /** The vendor declined to answer this question. */
    record Refused(String reason) implements YesNoAnswer, ChoiceAnswer, ScoreAnswer {
        @Override
        public boolean accepted() {
            return false;
        }
    }

    /**
     * No usable answer, and not a refusal: the vendor's answer to this question was invalid (code
     * {@code MODEL_OUTPUT_INVALID}) or the question could not be asked (code {@code DECISION_NO_OPTIONS}). The other
     * questions of the decision are unaffected.
     */
    record Failed(String code, String reason) implements YesNoAnswer, ChoiceAnswer, ScoreAnswer {
        @Override
        public boolean accepted() {
            return false;
        }
    }
}
