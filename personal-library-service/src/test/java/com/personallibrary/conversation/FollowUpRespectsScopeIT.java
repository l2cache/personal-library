package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.Test;

/**
 * Follow-ups, on any branch, search the conversation's scope as it is when they are asked; an answer keeps the scope it
 * was made with.
 */
class FollowUpRespectsScopeIT extends AbstractTreeIT {

    private List<UUID> booksOf(UUID answer) {
        return passageRows(answer).stream().map(r -> (UUID) r.get("book_id")).distinct().toList();
    }

    @Test
    void aFollowUpStaysInTheScopeAndAChangedScopeAppliesToLaterQuestionsOnly() {
        Conversation c = conversation(new SourceScope.OneBook(bookA), "{\"neighbours\":0,\"limit\":3}");
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked a2 = fixture.ask(c.id(), SECOND);
        assertThat(booksOf(a1.answer().id())).containsExactly(bookA);
        assertThat(booksOf(a2.answer().id())).containsExactly(bookA);

        conversations.update(c.id(), null, ConversationFixture.settings(new SourceScope.OneBook(bookB),
                GroundingMode.LIBRARY_FIRST));
        Asked a3 = fixture.ask(c.id(), "and what else about them?");

        assertThat(booksOf(a3.answer().id())).containsExactly(bookB);
        // the earlier answers keep the scope they were made with
        assertThat(booksOf(a1.answer().id())).containsExactly(bookA);
        Message stored = tree(c.id()).find(a1.answer().id()).orElseThrow();
        assertThat(stored.snapshot().scope().books()).extracting(b -> b.bookId()).containsExactly(bookA);
        assertThat(a3.answer().snapshot().scope().books()).extracting(b -> b.bookId()).containsExactly(bookB);
    }

    @Test
    void aFollowUpOnAnotherBranchUsesTheScopeToo() {
        Conversation c = conversation(new SourceScope.OneBook(bookA), "{\"neighbours\":0,\"limit\":3}");
        Asked a1 = fixture.ask(c.id(), FIRST);
        fixture.ask(c.id(), SECOND);
        conversations.update(c.id(), null, ConversationFixture.settings(new SourceScope.OneBook(bookB),
                GroundingMode.LIBRARY_FIRST));

        Asked branch = fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null);
        Asked onBranch = fixture.ask(c.id(), "and the next one?");

        assertThat(booksOf(branch.answer().id())).containsExactly(bookB);
        assertThat(booksOf(onBranch.answer().id())).containsExactly(bookB);
        // the history of the branch is the path to it: the first exchange and the branch, never the other branch
        assertThat(onBranch.answer().snapshot().search().used()).isEqualTo(OTHER + " and the next one?");
        // a regeneration of the first answer still uses the scope that answer had, unless the owner changes it
        Asked again = fixture.regenerate(a1.answer().id(), null);
        assertThat(booksOf(again.answer().id())).containsExactly(bookA);
        Asked moved = fixture.regenerate(a1.answer().id(), ConversationFixture.settings(new SourceScope.OneBook(bookB),
                GroundingMode.LIBRARY_FIRST));
        assertThat(booksOf(moved.answer().id())).containsExactly(bookB);
    }
}
