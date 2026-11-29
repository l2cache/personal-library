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
}
