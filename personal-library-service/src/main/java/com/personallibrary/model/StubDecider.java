package com.personallibrary.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scripts the answers of the offline stub vendor for one decision file, where a test needs a fixed outcome. Implement
 * it as a bean next to the code that owns the decision; beans are discovered by component scan, there is no registry.
 * Questions the decider does not answer fall back to the stub's generic lexical scoring.
 */
public interface StubDecider {

    /** Id of the decision file this decider answers. */
    String decisionId();

    /** @return verdicts by question key ({@code name} or {@code name#itemKey}) */
    Map<String, Verdict> decide(Request request);

    /** @param state the rendered state; @param questions the questions of this vendor request */
    record Request(String decisionId, String state, List<Question> questions) {
    }

    /**
     * @param key     {@code name} or {@code name#itemKey}
     * @param type    {@code yes-no}, {@code choice} or {@code score}
     * @param text    rendered instructions
     * @param options option names of a choice, level labels of a score, empty for yes-no
     */
    record Question(String key, String type, String text, List<String> options) {
    }

    /** A scripted answer. */
    sealed interface Verdict {
    }

    record YesNoVerdict(double probability) implements Verdict {
    }

    /** @param probabilities option name to probability; the option with the highest one is chosen */
    record ChoiceVerdict(Map<String, Double> probabilities) implements Verdict {
    }

    /** @param probabilities one per level, counted from level 0 */
    record ScoreVerdict(List<Double> probabilities) implements Verdict {
    }

    record RefusalVerdict(String reason) implements Verdict {
    }

    static Verdict yes(double probability) {
        return new YesNoVerdict(probability);
    }

    /** Chooses {@code option} with probability {@code p}; the rest is spread evenly over the other options. */
    static Verdict choose(List<String> options, String option, double p) {
        Map<String, Double> probabilities = new LinkedHashMap<>();
        double rest = options.size() > 1 ? (1 - p) / (options.size() - 1) : 0;
        options.forEach(o -> probabilities.put(o, o.equals(option) ? p : rest));
        return new ChoiceVerdict(probabilities);
    }

    static Verdict score(List<Double> levelProbabilities) {
        return new ScoreVerdict(levelProbabilities);
    }

    static Verdict refuse(String reason) {
        return new RefusalVerdict(reason);
    }
}
