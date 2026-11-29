package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** Branching: a question asked after an earlier answer, switching between sibling branches, the active path. */
class BranchIT extends AbstractTreeIT {

    @Test
    void aQuestionAfterAnEarlierAnswerIsABranchThatSeesOnlyThePathToIt() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked a2 = fixture.ask(c.id(), SECOND);

        Asked a3 = fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null);

        UUID q2 = a2.answer().parentId();
        UUID q3 = a3.answer().parentId();
        MessageTree tree = tree(c.id());
        assertThat(tree.find(q3).orElseThrow().parentId()).isEqualTo(a1.answer().id());
        assertThat(tree.siblings(q2)).extracting(Message::id).containsExactly(q2, q3);
        // the model saw the first exchange only: the query is condensed from the first question, not from the second
        MessageSnapshot.SearchQuery search = a3.answer().snapshot().search();
        assertThat(search.source()).isEqualTo(MessageSnapshot.SearchQuery.Source.CONDENSED);
        assertThat(search.used()).isEqualTo(FIRST + " " + OTHER);
        // the branch is what the conversation shows now
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(a3.answer().id());
        assertThat(tree.path(a3.answer().id())).extracting(Message::id)
                .containsExactly(a1.answer().parentId(), a1.answer().id(), q3, a3.answer().id());
    }

    @Test
    void switchingBetweenSiblingBranchesRemembersWhereEachEnded() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked a2 = fixture.ask(c.id(), SECOND);
        Asked a3 = fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null);
        Asked a4 = fixture.askAfter(c.id(), a3.answer().id(), false, "and the third one?", null);
        UUID q2 = a2.answer().parentId();
        UUID q3 = a3.answer().parentId();

        // choose the first branch by its question: the path ends at the answer to it
        assertThat(conversations.selectPath(c.id(), q2).activeLeafId()).isEqualTo(a2.answer().id());
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(a2.answer().id());
        // choosing the second branch brings back its deepest end, not the answer to its first question
        assertThat(conversations.selectPath(c.id(), q3).activeLeafId()).isEqualTo(a4.answer().id());

        // a question without a parent follows the branch that is shown
        conversations.selectPath(c.id(), q2);
        Asked a5 = fixture.ask(c.id(), "one more about the first branch");
        assertThat(a5.answer().snapshot().search().used()).contains(SECOND);
        assertThat(tree(c.id()).find(a5.answer().parentId()).orElseThrow().parentId()).isEqualTo(a2.answer().id());
    }

    @Test
    void aQuestionAtTheRootIsAnotherFirstQuestionWithNoHistory() {
        Conversation c = conversation();
        fixture.ask(c.id(), FIRST);

        Asked other = fixture.askAfter(c.id(), null, true, OTHER, null);

        MessageTree tree = tree(c.id());
        assertThat(tree.roots()).hasSize(2);
        assertThat(tree.find(other.answer().parentId()).orElseThrow().parentId()).isNull();
        assertThat(other.answer().snapshot().search().source()).isEqualTo(MessageSnapshot.SearchQuery.Source.TYPED);
        assertThat(calls(other.answer().id(), "answer/condense-question")).isZero();
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(other.answer().id());
    }

    @Test
    void aBadParentIsRefused() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        Conversation elsewhere = conversation();

        assertThatThrownBy(() -> fixture.askAfter(c.id(), a1.answer().parentId(), false, OTHER, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PARENT_INVALID"));
        assertThatThrownBy(() -> fixture.askAfter(c.id(), a1.answer().id(), true, OTHER, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PARENT_CONFLICT"));
        assertThatThrownBy(() -> fixture.askAfter(elsewhere.id(), a1.answer().id(), false, OTHER, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PARENT_NOT_FOUND"));
        assertThatThrownBy(() -> conversations.selectPath(elsewhere.id(), a1.answer().id()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MESSAGE_NOT_FOUND"));
        assertThat(tree(c.id()).size()).isEqualTo(2);
    }

    @Test
    void anAnswerBeingWrittenBlocksTheOtherBranches() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        jdbc.update("UPDATE message SET status = 'STREAMING' WHERE id = ?", a1.answer().id());

        assertThatThrownBy(() -> fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ANSWER_IN_PROGRESS"));
        assertThatThrownBy(() -> conversations.selectPath(c.id(), a1.answer().parentId()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ANSWER_IN_PROGRESS"));
        assertThatThrownBy(() -> fixture.regenerate(a1.answer().id(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ANSWER_IN_PROGRESS"));
    }
}
