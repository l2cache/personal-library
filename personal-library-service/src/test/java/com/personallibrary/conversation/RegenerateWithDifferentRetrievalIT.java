package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** Regeneration: another answer to the same question with other settings; the first answer is kept. */
class RegenerateWithDifferentRetrievalIT extends AbstractTreeIT {

    @Test
    void anotherRetrievalGivesAnotherAnswerNextToTheOriginal() {
        Conversation c = conversation();
        Asked first = fixture.ask(c.id(), FIRST);
        assertThat(passageRows(first.answer().id())).hasSize(3);

        Asked again = fixture.regenerate(first.answer().id(),
                ConversationFixture.retrieval("{\"neighbours\":0,\"limit\":1}"));

        // a sibling under the same question; the original is untouched
        assertThat(again.answer().parentId()).isEqualTo(first.answer().parentId());
        assertThat(again.answer().id()).isNotEqualTo(first.answer().id());
        MessageTree tree = tree(c.id());
        assertThat(tree.siblings(again.answer().id())).extracting(Message::id)
                .containsExactly(first.answer().id(), again.answer().id());
        Message original = tree.find(first.answer().id()).orElseThrow();
        assertThat(original.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(original.content()).isEqualTo(first.answer().content());
        // different passages were recorded for each, and each snapshot says what it was made with
        assertThat(passageRows(first.answer().id())).hasSize(3);
        assertThat(passageRows(again.answer().id())).hasSize(1);
        assertThat(original.snapshot().retrieval().limit()).isEqualTo(3);
        assertThat(again.answer().snapshot().retrieval().limit()).isEqualTo(1);
        assertThat(again.answer().snapshot().regeneratedFrom()).isEqualTo(first.answer().id());
        assertThat(original.snapshot().regeneratedFrom()).isNull();
        // the conversation's own settings did not change, and the new answer is what it shows
        assertThat(conversations.get(c.id()).settings().retrieval().limit()).isEqualTo(3);
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(again.answer().id());
        // the question was not asked twice
        assertThat(tree.roots()).hasSize(1);
        assertThat(tree.children(first.answer().parentId())).hasSize(2);
        // calls are logged against the new answer with their own trace
        assertThat(again.answer().traceId()).isNotEqualTo(first.answer().traceId());
        assertThat(calls(again.answer().id(), "answer/answer")).isEqualTo(1);
    }

    @Test
    void whatTheOverrideLeavesOutStaysAsTheAnswerHadIt() {
        Conversation c = conversation();
        Asked first = fixture.ask(c.id(), FIRST, ConversationFixture.retrieval("{\"neighbours\":0,\"limit\":2}"), null);

        Asked again = fixture.regenerate(first.answer().id(), new ConversationSettings(null, null,
                GroundingMode.GENERAL, null, null, null));
        Asked third = fixture.regenerate(again.answer().id(), null);

        // the first answer was asked with a per-question limit of 2; the regenerations keep it
        assertThat(first.answer().snapshot().retrieval().limit()).isEqualTo(2);
        assertThat(again.answer().snapshot().retrieval().limit()).isEqualTo(2);
        assertThat(again.answer().snapshot().grounding()).isEqualTo(GroundingMode.GENERAL);
        // and a regeneration of the regeneration starts from it, not from the conversation's settings
        assertThat(third.answer().snapshot().grounding()).isEqualTo(GroundingMode.GENERAL);
        assertThat(third.answer().snapshot().regeneratedFrom()).isEqualTo(again.answer().id());
        assertThat(tree(c.id()).siblings(third.answer().id())).hasSize(3);
    }

    @Test
    void theModelSeesTheTurnsBeforeTheQuestionOnly() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked a2 = fixture.ask(c.id(), SECOND);

        Asked again = fixture.regenerate(a2.answer().id(), null);

        assertThat(again.answer().snapshot().search().typed()).isEqualTo(SECOND);
        assertThat(again.answer().snapshot().search().used()).isEqualTo(FIRST + " " + SECOND);
        // regenerating the first answer: nothing came before it, nothing after it is seen
        Asked first = fixture.regenerate(a1.answer().id(), null);
        assertThat(first.answer().snapshot().search().source()).isEqualTo(MessageSnapshot.SearchQuery.Source.TYPED);
        assertThat(calls(first.answer().id(), "answer/condense-question")).isZero();
        assertThat(tree(c.id()).siblings(first.answer().id())).hasSize(2);
        // the follow-up still hangs below the original answer
        assertThat(tree(c.id()).find(a2.answer().parentId()).orElseThrow().parentId()).isEqualTo(a1.answer().id());
    }

    @Test
    void searchingTheQuestionAsTypedIsASettingOfTheRetrieval() {
        Conversation c = conversation();
        fixture.ask(c.id(), FIRST);
        Asked follow = fixture.ask(c.id(), SECOND);
        assertThat(follow.answer().snapshot().search().source()).isEqualTo(MessageSnapshot.SearchQuery.Source.CONDENSED);

        Asked typed = fixture.regenerate(follow.answer().id(),
                ConversationFixture.retrieval("{\"neighbours\":0,\"limit\":3,\"rewriteQuery\":false}"));

        assertThat(typed.answer().snapshot().search().source()).isEqualTo(MessageSnapshot.SearchQuery.Source.TYPED);
        assertThat(typed.answer().snapshot().search().used()).isEqualTo(SECOND);
        assertThat(typed.answer().snapshot().retrieval().rewriteQuery()).isFalse();
        assertThat(calls(typed.answer().id(), "answer/condense-question")).isZero();
        assertThat(typed.answer().snapshot().promptVersions()).doesNotContainKey("answer/condense-question");
    }

    @Test
    void onlyAnAnswerCanBeMadeAgain() {
        Conversation c = conversation();
        Asked first = fixture.ask(c.id(), FIRST);

        assertThatThrownBy(() -> fixture.regenerate(first.answer().parentId(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MESSAGE_NOT_AN_ANSWER"));
        assertThatThrownBy(() -> fixture.regenerate(java.util.UUID.randomUUID(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MESSAGE_NOT_FOUND"));
    }
}
