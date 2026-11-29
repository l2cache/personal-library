package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.Test;

/**
 * An Auto question is routed by the decision {@code answer/route-intent}: the intent, its source and how it was chosen
 * are stored with the exchange; another intent is asked again as a sibling version that leaves the first one as it was.
 */
class RoutedIntentIT extends AbstractIntentIT {

    @Test
    void summariseChapterThreeIsRoutedToSummarizeAndMarkedRouted() {
        Conversation c = conversation(chapter(2));

        Asked asked = ask(c.id(), "Please summarise chapter 3 for me", null, null, true);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(asked.answer().intentSource()).isEqualTo("ROUTED");
        MessageSnapshot.Routing routing = asked.answer().snapshot().routing();
        assertThat(routing.accepted()).isTrue();
        assertThat(routing.chosen()).isEqualTo(Intent.SUMMARIZE);
        assertThat(routing.options()).contains(Intent.ANSWER, Intent.SUMMARIZE);
        assertThat(routing.callId()).isNotNull();
        assertThat(asked.answer().snapshot().promptVersions()).containsKey("answer/summarize")
                .doesNotContainKey("answer/answer");
        Message question = store.findMessage(asked.answer().parentId()).orElseThrow();
        assertThat(question.intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(question.intentSource()).isEqualTo("ROUTED");
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase).startsWith("ROUTING");
        // the decision went through the classification path: it is a call of its own in the log
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE id = ? AND lower(role) = 'classification' AND purpose = 'answer.route'",
                Integer.class, routing.callId())).isEqualTo(1);
    }

    @Test
    void aPlainQuestionIsRoutedToAnswer() {
        Asked asked = ask(conversation(chapter(0)).id(), "What guards the consistency boundary?", null, null, true);

        assertThat(asked.answer().intent()).isEqualTo(Intent.ANSWER);
        assertThat(asked.answer().intentSource()).isEqualTo("ROUTED");
        assertThat(asked.answer().snapshot().routing().accepted()).isTrue();
    }

    @Test
    void aChoiceBelowTheThresholdFallsBackToAnswerAndSaysSo() {
        Asked asked = ask(conversation(chapter(0)).id(), "Summarise ROUTELOW this chapter", null, null, true);

        assertThat(asked.answer().intent()).isEqualTo(Intent.ANSWER);
        assertThat(asked.answer().intentSource()).isEqualTo("ROUTED");
        MessageSnapshot.Routing routing = asked.answer().snapshot().routing();
        assertThat(routing.accepted()).isFalse();
        assertThat(routing.chosen()).isEqualTo(Intent.SUMMARIZE);
        assertThat(routing.probability()).isLessThan(0.6);
    }

    @Test
    void aDecisionThatFailsFallsBackToAnswerAndKeepsTheReason() {
        Asked asked = ask(conversation(chapter(0)).id(), "Summarise ROUTEFAIL this chapter", null, null, true);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().intent()).isEqualTo(Intent.ANSWER);
        MessageSnapshot.Routing routing = asked.answer().snapshot().routing();
        assertThat(routing.accepted()).isFalse();
        assertThat(routing.chosen()).isNull();
    }

    @Test
    void aSummaryIsNotAnOptionWhenTheScopeIsSeveralBooks() {
        Conversation c = conversation(new SourceScope.SelectedBooks(java.util.List.of(builders, garden)));

        Asked asked = ask(c.id(), "Summarise the books", null, null, true);

        assertThat(asked.answer().intent()).isEqualTo(Intent.ANSWER);
        assertThat(asked.answer().snapshot().routing().options()).doesNotContain(Intent.SUMMARIZE);
    }

    @Test
    void askingAgainWithAnotherIntentMakesASiblingAndLeavesTheFirstAnswerAlone() {
        Conversation c = conversation(chapter(0));
        Asked first = ask(c.id(), "Summarise this chapter", null, null, true);
        UUID questionId = first.answer().parentId();

        Asked again = fixture.regenerate(first.answer().id(), new RegenerateOverride(null, null, null, null, null,
                Intent.EXPLAIN, null));

        assertThat(again.answer().parentId()).isEqualTo(questionId);
        assertThat(again.answer().id()).isNotEqualTo(first.answer().id());
        assertThat(again.answer().intent()).isEqualTo(Intent.EXPLAIN);
        assertThat(again.answer().intentSource()).isEqualTo("USER");
        assertThat(again.answer().snapshot().regeneratedFrom()).isEqualTo(first.answer().id());
        Message original = store.findMessage(first.answer().id()).orElseThrow();
        assertThat(original.intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(original.intentSource()).isEqualTo("ROUTED");
        assertThat(original.content()).isEqualTo(first.answer().content());
        assertThat(store.findMessage(questionId).orElseThrow().intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(store.messages(c.id()).stream().filter(m -> questionId.equals(m.parentId())).count()).isEqualTo(2);

        // a version made again without naming an intent keeps the one of the answer it comes from, routed or not
        Asked same = fixture.regenerate(first.answer().id(), RegenerateOverride.none());
        assertThat(same.answer().intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(same.answer().intentSource()).isEqualTo("ROUTED");
    }

    @Test
    void aFollowUpIsAskedWithItsOwnIntent() {
        Conversation c = conversation(chapter(0));
        Asked first = ask(c.id(), "Summarise this chapter", Intent.SUMMARIZE, null, false);

        Asked second = ask(c.id(), "And what does it mean for the root?", null, null, false);

        assertThat(second.answer().intent()).isEqualTo(Intent.ANSWER);
        assertThat(second.answer().intentSource()).isEqualTo("USER");
        assertThat(store.findMessage(first.answer().id()).orElseThrow().intent()).isEqualTo(Intent.SUMMARIZE);
    }
}
