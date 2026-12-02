package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.personallibrary.knowledge.KnowledgeStages;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageBusyException;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

/** The turn of a library-wide stage: one holder, and the books that found it taken follow in the order they came. */
class KnowledgeTurnTest {

    private static KnowledgeLocks.Turn turn() {
        return new KnowledgeLocks.Turn(KnowledgeStages.OVERLAP, "the comparison of another book",
                new DefaultListableBeanFactory().getBeanProvider(ProcessingService.class));
    }

    private static BookId book() {
        return new BookId(UUID.randomUUID());
    }

    @Test
    void aBookThatFindsTheTurnTakenIsToldToComeBackAndDoesNotWait() {
        KnowledgeLocks.Turn turn = turn();
        BookId first = book();
        BookId second = book();
        turn.enter(first);

        assertThatThrownBy(() -> turn.enter(second)).isInstanceOf(StageBusyException.class)
                .hasMessageContaining("is running")
                .satisfies(e -> assertThat(((StageBusyException) e).retryAfter()).isEqualTo(KnowledgeLocks.NEXT_PAUSE));
        turn.leave(first);
        turn.enter(second);
        assertThat(turn.held()).isTrue();
    }

    @Test
    void theTurnGoesToTheBookThatCameFirstNotToANewcomer() {
        KnowledgeLocks.Turn turn = turn();
        BookId holder = book();
        BookId early = book();
        BookId late = book();
        BookId newcomer = book();
        turn.enter(holder);
        assertThatThrownBy(() -> turn.enter(early)).isInstanceOf(StageBusyException.class);
        assertThatThrownBy(() -> turn.enter(late)).isInstanceOf(StageBusyException.class)
                .hasMessageContaining("1 book is in line before this one")
                .satisfies(e -> assertThat(((StageBusyException) e).retryAfter()).isEqualTo(KnowledgeLocks.WAIT_PAUSE));
        turn.leave(holder);

        assertThatThrownBy(() -> turn.enter(newcomer)).as("the turn is free but not this book's")
                .isInstanceOf(StageBusyException.class);
        assertThatThrownBy(() -> turn.enter(late)).isInstanceOf(StageBusyException.class);
        turn.enter(early);
        turn.leave(early);
        turn.enter(late);
        turn.leave(late);
        turn.enter(newcomer);
        assertThat(turn.held()).isTrue();
    }

    @Test
    void aTurnWithSeveralPlacesLetsThemRunTogetherAndKeepsTheLineInOrder() {
        int[] capacity = {2};
        KnowledgeLocks.Turn turn = new KnowledgeLocks.Turn(KnowledgeStages.OVERLAP, "the comparison of another book",
                new DefaultListableBeanFactory().getBeanProvider(ProcessingService.class), () -> capacity[0]);
        BookId one = book();
        BookId two = book();
        BookId early = book();
        BookId late = book();
        turn.enter(one);
        turn.enter(two);
        assertThatThrownBy(() -> turn.enter(early)).isInstanceOf(StageBusyException.class)
                .hasMessageContaining("is running (2 at a time)");
        assertThatThrownBy(() -> turn.enter(late)).isInstanceOf(StageBusyException.class)
                .hasMessageContaining("1 book is in line before this one");
        turn.leave(one);
        assertThatThrownBy(() -> turn.enter(late)).as("the first of the line is served first")
                .isInstanceOf(StageBusyException.class);
        turn.enter(early);
        turn.leave(two);
        turn.enter(late);
        capacity[0] = 3;
        turn.enter(book());
        assertThat(turn.held()).isTrue();
    }
}
