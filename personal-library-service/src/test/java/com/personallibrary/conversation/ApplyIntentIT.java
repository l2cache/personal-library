package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** An APPLY question carries the problem it is applied to; the problem is stored with the exchange. */
class ApplyIntentIT extends AbstractIntentIT {

    private static final String PROBLEM = "Outside objects hold references only to the root and guards the boundary";

    @Test
    void theProblemReachesThePromptAndIsStoredOnTheQuestionAndTheAnswer() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "aggregate root guards consistency boundary", Intent.APPLY, new IntentInputs(PROBLEM, null),
                false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().content()).startsWith("For the problem \"Outside objects hold references only to\"");
        assertThat(asked.answer().intentInputs().problem()).isEqualTo(PROBLEM);
        assertThat(store.findMessage(asked.answer().parentId()).orElseThrow().intentInputs().problem()).isEqualTo(PROBLEM);
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.answer().snapshot().promptVersions()).containsKey("answer/apply");
    }

    @Test
    void theProblemIsRequiredAndBounded() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        assertThatThrownBy(() -> ask(c.id(), "How do the rules help?", Intent.APPLY, null, false))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INTENT_INPUT_MISSING"));
        assertThatThrownBy(() -> ask(c.id(), "How do the rules help?", Intent.APPLY, new IntentInputs("  ", null), false))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INTENT_INPUT_MISSING"));
        assertThatThrownBy(() -> ask(c.id(), "How do the rules help?", Intent.APPLY,
                new IntentInputs("x".repeat(IntentInputs.MAX_PROBLEM_CHARS + 1), null), false))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INTENT_INPUT_TOO_LONG"));
        assertThat(store.messages(c.id())).isEmpty();
    }

    @Test
    void aRoutedApplyUsesTheQuestionAsTheProblem() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "Apply this to my problem: orders change without the root knowing", null, null, true);

        assertThat(asked.answer().intent()).isEqualTo(Intent.APPLY);
        assertThat(asked.answer().intentSource()).isEqualTo("ROUTED");
        assertThat(asked.answer().intentInputs().problem()).startsWith("Apply this to my problem");
    }

    @Test
    void anotherVersionAsksForTheProblemWhenItChangesToApply() {
        Conversation c = conversation(new SourceScope.OneBook(builders));
        Asked first = ask(c.id(), "What guards the boundary?", Intent.ANSWER, null, false);

        assertThatThrownBy(() -> fixture.regenerate(first.answer().id(), new RegenerateOverride(null, null, null, null,
                null, Intent.APPLY, null))).isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("INTENT_INPUT_MISSING"));
        Asked applied = fixture.regenerate(first.answer().id(), new RegenerateOverride(null, null, null, null, null,
                Intent.APPLY, new IntentInputs(PROBLEM, null)));
        assertThat(applied.answer().intentInputs().problem()).isEqualTo(PROBLEM);
        assertThat(store.findMessage(first.answer().id()).orElseThrow().intentInputs()).isNull();
    }

    @Test
    void theMarkedApplicationSurvivesTheCheckAndTheRepairWhileUnmarkedAndBookFactSentencesDoNot() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "aggregate root guards consistency boundary UNMARKED APPBOOK REPAIRECHO", Intent.APPLY,
                new IntentInputs(PROBLEM, null), false);

        Message answer = asked.answer();
        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        AnswerReport.Support support = answer.report().support();
        assertThat(support.flaggedFirst()).as("the unmarked uncited sentence and the marked book fact").isEqualTo(2);
        assertThat(support.repaired()).isTrue();
        assertThat(support.applied()).as("counted apart from the checked sentences").isEqualTo(1);
        assertThat(answer.unsupportedClaims()).isEmpty();
        // the application is kept, with its tags, and so is the answer about the problem
        assertThat(answer.content()).startsWith("For the problem \"Outside objects hold references only to\"")
                .contains("<app>For your problem, this idea would carry over to your own case.</app>")
                .doesNotContain("BOOKFACT").doesNotContain("A plain statement about the subject matter");
        // the repair was given the problem and what the intent needs
        assertThat(answer.content()).contains("Repair saw:").contains("The owner's problem = " + PROBLEM)
                .contains("applies the books to the owner's problem");
        // reopening shows the same text
        assertThat(store.findMessage(answer.id()).orElseThrow().content()).isEqualTo(answer.content());
    }

    @Test
    void anotherVersionOfAnApplyAnswerKeepsTheMarkedApplication() {
        Conversation c = conversation(new SourceScope.OneBook(builders));
        Asked first = ask(c.id(), "aggregate root guards consistency boundary", Intent.APPLY,
                new IntentInputs(PROBLEM, null), false);

        Asked again = fixture.regenerate(first.answer().id(), new RegenerateOverride(null, null, null, null, null, null,
                null));

        assertThat(again.answer().content()).contains("<app>For your problem, this idea would carry over to your own case.</app>");
        assertThat(again.answer().report().support().applied()).isEqualTo(1);
        assertThat(again.answer().report().support().flaggedFirst()).isZero();
    }

    @Test
    void otherIntentsDoNotKeepAnApplicationSpan() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "aggregate root guards consistency boundary", Intent.ANSWER, null, false);

        assertThat(asked.answer().content()).doesNotContain("<app>");
        assertThat(asked.answer().report().support().applied()).isZero();
    }
}
