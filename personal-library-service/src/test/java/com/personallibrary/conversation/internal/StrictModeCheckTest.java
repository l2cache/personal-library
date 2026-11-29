package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.TokenUsage;

import org.junit.jupiter.api.Test;

class StrictModeCheckTest {

    private static final List<StrictModeCheck.Item> ITEMS = List.of(
            new StrictModeCheck.Item(0, "A cited and supported claim.", List.of("P1")),
            new StrictModeCheck.Item(1, "A substantive claim without a citation.", List.of()),
            new StrictModeCheck.Item(2, "A cited claim the passages do not support.", List.of("P2")),
            new StrictModeCheck.Item(3, "Here is what the sources say:", List.of()),
            new StrictModeCheck.Item(4, "A claim whose verdict is missing.", List.of("P1")),
            new StrictModeCheck.Item(5, "A cited claim whose support is missing.", List.of("P1")));

    private static DecisionAnswer yes(double p, boolean accepted) {
        return new DecisionAnswer.YesNo(p, accepted);
    }

    private static DecisionOutcome outcome(Map<String, DecisionAnswer> answers) {
        return new DecisionOutcome(null, List.of(), null, "stub", 1, null, TokenUsage.NONE, 0, answers, Map.of());
    }

    @Test
    void flagsUncitedSubstantiveAndCitedButUnsupportedAndIgnoresTheRest() {
        Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
        answers.put("substantive#0", yes(0.9, true));
        answers.put("supported#0", yes(0.9, true));
        answers.put("substantive#1", yes(0.9, true));
        answers.put("supported#1", yes(0.9, true)); // an uncited sentence is flagged whatever the second answer says
        answers.put("substantive#2", yes(0.8, true));
        answers.put("supported#2", yes(0.2, false));
        answers.put("substantive#3", yes(0.1, false));
        answers.put("supported#3", yes(0.1, false));
        answers.put("substantive#4", new DecisionAnswer.Refused("declined"));
        answers.put("supported#4", yes(0.9, true));
        answers.put("substantive#5", yes(0.9, true));
        answers.put("supported#5", new DecisionAnswer.Failed("MODEL_OUTPUT_INVALID", "bad"));

        StrictModeCheck.Verdict verdict = StrictModeCheck.evaluate(ITEMS, outcome(answers));

        assertThat(verdict.flagged()).extracting(StrictModeCheck.Flag::sentence).containsExactly(1, 2);
        assertThat(verdict.flagged()).extracting(StrictModeCheck.Flag::reason).containsExactly("UNCITED", "UNSUPPORTED");
        assertThat(verdict.flagged().get(0).probability()).isNull();
        assertThat(verdict.flagged().get(1).probability()).isEqualTo(0.2);
        assertThat(verdict.unchecked()).containsExactly(4, 5);
    }

    @Test
    void anAnswerWhereEverythingIsSupportedFlagsNothing() {
        Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
        answers.put("substantive#0", yes(0.9, true));
        answers.put("supported#0", yes(0.9, true));

        StrictModeCheck.Verdict verdict = StrictModeCheck.evaluate(ITEMS.subList(0, 1), outcome(answers));

        assertThat(verdict.flagged()).isEmpty();
        assertThat(verdict.unchecked()).isEmpty();
    }
}
