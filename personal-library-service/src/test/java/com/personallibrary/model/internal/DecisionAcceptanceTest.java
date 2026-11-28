package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.ModelException;

class DecisionAcceptanceTest {

    private static final DecisionSpec SPEC = DecisionFiles.spec(DecisionFiles.FULL);

    private static DecisionRenderer.RenderedQuestion question(String name) {
        var rendered = DecisionRenderer.render(SPEC, Map.of(
                "book", Map.of("title", "T"),
                "candidates", List.of(Map.of("key", "c1", "name", "N", "description", "D")),
                "entries", List.of(Map.of("key", "e1", "title", "Index")),
                "proposals", List.of(Map.of("key", "p1", "name", "DDD", "candidates", List.of(
                        Map.of("key", "tag-1", "name", "A", "description", "d"))))));
        return rendered.questions().stream().filter(q -> q.name().equals(name)).findFirst().orElseThrow();
    }

    private static Map<String, Double> probabilities(Object... pairs) {
        Map<String, Double> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], ((Number) pairs[i + 1]).doubleValue());
        }
        return map;
    }

    @Test
    void yesNoIsAcceptedAtOrAboveTheThreshold() {
        var q = question("applies");

        var below = (DecisionAnswer.YesNo) DecisionAcceptance.apply(q, new DecisionVendor.RawYesNo(0.69), "typesafe");
        var at = (DecisionAnswer.YesNo) DecisionAcceptance.apply(q, new DecisionVendor.RawYesNo(0.70), "typesafe");

        assertThat(below.accepted()).isFalse();
        assertThat(at.accepted()).isTrue();
        assertThat(at.probability()).isEqualTo(0.70);
    }

    @Test
    void thresholdCanDifferPerAnsweringVendor() {
        var q = question("applies");
        var raw = new DecisionVendor.RawYesNo(0.72);

        assertThat(DecisionAcceptance.apply(q, raw, "typesafe").accepted()).isTrue();
        assertThat(DecisionAcceptance.apply(q, raw, "openai").accepted()).isFalse();
        // A vendor without an override uses the default threshold.
        assertThat(DecisionAcceptance.apply(q, raw, "stub").accepted()).isTrue();
    }

    @Test
    void choiceNeedsConfidenceAndNotTheAbstainOption() {
        var q = question("same-as");
        var confident = new DecisionVendor.RawChoice("tag-1", 0.8, probabilities("tag-1", 0.8, "NEW", 0.2));
        var unsure = new DecisionVendor.RawChoice("tag-1", 0.55, probabilities("tag-1", 0.55, "NEW", 0.45));
        var abstain = new DecisionVendor.RawChoice("NEW", 0.9, probabilities("tag-1", 0.1, "NEW", 0.9));

        var a = (DecisionAnswer.Choice) DecisionAcceptance.apply(q, confident, "typesafe");
        var b = (DecisionAnswer.Choice) DecisionAcceptance.apply(q, unsure, "typesafe");
        var c = (DecisionAnswer.Choice) DecisionAcceptance.apply(q, abstain, "typesafe");

        assertThat(a.accepted()).isTrue();
        assertThat(a.abstained()).isFalse();
        assertThat(b.accepted()).isFalse();
        assertThat(c.accepted()).isFalse();
        assertThat(c.abstained()).isTrue();
        assertThat(a.probabilities().keySet()).containsExactly("tag-1", "NEW");
    }

    @Test
    void choiceFillsMissingProbabilitiesWithZeroInTheOrderOfTheFile() {
        var q = question("kind");

        var answer = (DecisionAnswer.Choice) DecisionAcceptance.apply(q,
                new DecisionVendor.RawChoice("CHAPTER", null, probabilities("CHAPTER", 0.9)), "typesafe");

        assertThat(answer.probabilities()).containsExactly(Map.entry("CHAPTER", 0.9), Map.entry("BACK_MATTER", 0.0));
        assertThat(answer.confidence()).isEqualTo(0.9);
        assertThat(answer.accepted()).isTrue();
    }

    @Test
    void scoreNeedsConfidenceAndTheMinimumLevel() {
        var q = question("overlap");

        var high = (DecisionAnswer.Score) DecisionAcceptance.apply(q,
                new DecisionVendor.RawScore(2.8, 3, 0.7, List.of(0.0, 0.1, 0.2, 0.7)), "typesafe");
        var lowLevel = (DecisionAnswer.Score) DecisionAcceptance.apply(q,
                new DecisionVendor.RawScore(0.2, 0, 0.9, List.of(0.9, 0.1, 0.0, 0.0)), "typesafe");
        var unsure = (DecisionAnswer.Score) DecisionAcceptance.apply(q,
                new DecisionVendor.RawScore(2.0, 2, 0.4, List.of(0.2, 0.2, 0.4, 0.2)), "typesafe");

        assertThat(high.accepted()).isTrue();
        assertThat(high.levelLabel()).isEqualTo("near-duplicate");
        assertThat(high.value()).isEqualTo(2.8);
        assertThat(lowLevel.accepted()).as("level 0 is below min-level 2").isFalse();
        assertThat(unsure.accepted()).as("confidence 0.4 is below accept-at 0.5").isFalse();
    }

    @Test
    void scoreProbabilitiesArePaddedToTheNumberOfLevels() {
        var q = question("overlap");

        var s = (DecisionAnswer.Score) DecisionAcceptance.apply(q,
                new DecisionVendor.RawScore(3, 3, 0.7, List.of(0.0, 0.0, 0.0, 0.7)), "openai");
        var padded = (DecisionAnswer.Score) DecisionAcceptance.apply(q,
                new DecisionVendor.RawScore(3, 3, 0.7, List.of(0.3)), "openai");

        assertThat(s.probabilities()).hasSize(4);
        assertThat(padded.probabilities()).containsExactly(0.3, 0.0, 0.0, 0.0);
    }

    @Test
    void aRefusalIsNeverAccepted() {
        var answer = DecisionAcceptance.apply(question("applies"), new DecisionVendor.RawRefusal("policy"),
                "openai");

        assertThat(answer).isInstanceOf(DecisionAnswer.Refused.class);
        assertThat(answer.accepted()).isFalse();
        assertThat(((DecisionAnswer.Refused) answer).reason()).isEqualTo("policy");
    }

    @Test
    void anOptionOutsideTheFileIsAnInvalidAnswer() {
        assertThatThrownBy(() -> DecisionAcceptance.apply(question("kind"),
                new DecisionVendor.RawChoice("INVENTED", 0.9, probabilities("INVENTED", 0.9)), "typesafe"))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("MODEL_OUTPUT_INVALID");
    }

    @Test
    void aWrongAnswerTypeIsAnInvalidAnswer() {
        assertThatThrownBy(() -> DecisionAcceptance.apply(question("kind"), new DecisionVendor.RawYesNo(0.9),
                "typesafe")).isInstanceOf(ModelException.class).extracting("code").isEqualTo("MODEL_OUTPUT_INVALID");
    }
}
