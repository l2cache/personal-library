package com.personallibrary.model;

import java.util.List;
import java.util.Map;

/**
 * The typed answer to one question. {@code accepted} is computed by the gateway from the thresholds of the decision
 * file, so callers branch on it and never on raw numbers. A question the vendor refused to answer is {@link Refused}
 * and never accepted.
 */
public sealed interface DecisionAnswer {

    boolean accepted();

    /** Answer of a {@code yes-no} question: {@code YesNo} or {@link Refused}. */
    sealed interface YesNoAnswer extends DecisionAnswer {
    }

    /** Answer of a {@code choice} question: {@code Choice} or {@link Refused}. */
    sealed interface ChoiceAnswer extends DecisionAnswer {
    }

    /** Answer of a {@code score} question: {@code Score} or {@link Refused}. */
    sealed interface ScoreAnswer extends DecisionAnswer {
    }

    /** @param accepted {@code probability >= accept-at} */
    record YesNo(double probability, boolean accepted) implements YesNoAnswer {
    }

    /**
     * @param option        the option with the highest probability
     * @param probabilities option name to probability, in the order of the file
     * @param accepted      {@code confidence >= accept-at} and the option is not the declared abstain option
     * @param abstained     the chosen option is the declared abstain option
     */
    record Choice(String option, double confidence, Map<String, Double> probabilities, boolean accepted,
            boolean abstained) implements ChoiceAnswer {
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
}
