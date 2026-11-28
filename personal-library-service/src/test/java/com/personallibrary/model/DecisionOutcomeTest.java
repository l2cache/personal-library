package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class DecisionOutcomeTest {

    private static DecisionOutcome outcome() {
        Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
        answers.put("tag#a", new DecisionAnswer.YesNo(0.9, true, false));
        answers.put("tag#b", new DecisionAnswer.YesNo(0.05, false, true));
        answers.put("tag#c", new DecisionAnswer.YesNo(0.5, false, false));
        answers.put("tag#d", new DecisionAnswer.Refused("policy"));
        answers.put("kind", new DecisionAnswer.Failed("MODEL_OUTPUT_INVALID", "not an option"));
        answers.put("same", new DecisionAnswer.Choice("NEW", 1.0, Map.of("NEW", 1.0), false, true, true));
        return new DecisionOutcome(UUID.randomUUID(), List.of(), new ResolvedModel("typesafe", "jev-1.14.0",
                "typesafe", "jev-1.14.0", "prompt", null), "jev-1.14.0", 1, UUID.randomUUID(), TokenUsage.NONE, 5,
                answers, Map.of("tag", List.of("a", "b", "c", "d"), "empty", List.of()));
    }

    @Test
    void aTypoInAQuestionOrItemKeyThrowsInsteadOfReadingAsNothingAccepted() {
        var o = outcome();

        assertThatThrownBy(() -> o.accepted("tag", "zzz")).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("DECISION_QUESTION_UNKNOWN");
        assertThatThrownBy(() -> o.accepted("tagg", "a")).extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
        assertThatThrownBy(() -> o.acceptedItems("tagg")).extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
        assertThatThrownBy(() -> o.itemKeys("tagg")).extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
        assertThatThrownBy(() -> o.itemKeys("kind")).as("a question without for-each has no item keys")
                .extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
        assertThatThrownBy(() -> o.usable("nope", null)).extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
    }

    @Test
    void anEmptyListIsKnownAndHasNoItems() {
        assertThat(outcome().itemKeys("empty")).isEmpty();
        assertThat(outcome().acceptedItems("empty")).isEmpty();
    }

    @Test
    void acceptedItemsAreTheAcceptedOnesInListOrder() {
        assertThat(outcome().acceptedItems("tag")).containsExactly("a");
        assertThat(outcome().accepted("tag", "a")).isTrue();
        assertThat(outcome().accepted("tag", "d")).isFalse();
    }

    @Test
    void confidentNoSeparatesNoFromUnsure() {
        var o = outcome();

        assertThat(o.confidentNoItems("tag")).containsExactly("b");
        assertThat(((DecisionAnswer.YesNo) o.yesNo("tag", "c")).isUnsure()).isTrue();
        assertThat(((DecisionAnswer.YesNo) o.yesNo("tag", "b")).isConfidentNo()).isTrue();
    }

    @Test
    void refusedAndFailedAnswersAreExplicitWithoutPatternMatching() {
        var o = outcome();

        assertThat(o.complete()).isFalse();
        assertThat(o.unusableAnswers()).containsOnlyKeys("tag#d", "kind");
        assertThat(o.answer("tag", "d").isRefused()).isTrue();
        assertThat(o.answer("kind", null).isFailed()).isTrue();
        assertThat(o.usable("tag", "a")).isTrue();
        assertThat(o.usable("kind", null)).isFalse();
        assertThat(o.answer("tag", "d").problem()).isEqualTo("refused: policy");
        assertThat(o.answer("kind", null).problem()).isEqualTo("MODEL_OUTPUT_INVALID: not an option");
        assertThat(o.answer("tag", "a").problem()).isNull();
    }

    @Test
    void aLocallyDecidedChoiceSaysSo() {
        var same = outcome().answer("same", null);

        assertThat(same.isLocal()).isTrue();
        assertThat(same.accepted()).isFalse();
        assertThat(same.isUsable()).isTrue();
    }
}
