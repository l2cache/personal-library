package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.UuidV7;

import org.junit.jupiter.api.Test;

class MessageTreeTest {

    private final UUID conversation = UuidV7.generate();

    private String last = "";

    /** Ids made inside one millisecond need not rise; the tree orders by id, so make them rise. */
    private UUID next() {
        UUID id;
        do {
            id = UuidV7.generate();
        } while (id.toString().compareTo(last) <= 0);
        last = id.toString();
        return id;
    }

    private Message message(UUID parent, Message.Role role) {
        return new Message(next(), conversation, parent, role, null, null, "", List.of(), null, null,
                Message.Status.COMPLETE, null, null, null, Instant.now(), Instant.now(), null, null, null);
    }

    /**
     * q1 - a1 - q2 - a2
     *         \ - q3 - a3 - q4 - a4      (q3 is a branch after a1)
     * q1 - a1b                            (a1b is a regeneration of a1)
     * r1 - ra                             (another first question)
     */
    private final Message q1 = message(null, Message.Role.USER);
    private final Message a1 = message(q1.id(), Message.Role.ASSISTANT);
    private final Message a1b = message(q1.id(), Message.Role.ASSISTANT);
    private final Message q2 = message(a1.id(), Message.Role.USER);
    private final Message a2 = message(q2.id(), Message.Role.ASSISTANT);
    private final Message q3 = message(a1.id(), Message.Role.USER);
    private final Message a3 = message(q3.id(), Message.Role.ASSISTANT);
    private final Message q4 = message(a3.id(), Message.Role.USER);
    private final Message a4 = message(q4.id(), Message.Role.ASSISTANT);
    private final Message r1 = message(null, Message.Role.USER);
    private final Message ra = message(r1.id(), Message.Role.ASSISTANT);

    private MessageTree tree() {
        // handed over in no particular order: the tree orders by id
        return new MessageTree(List.of(ra, a4, q2, q1, a3, r1, a1b, q4, a1, a2, q3));
    }

    @Test
    void theRootsAreTheFirstQuestionsOldestFirst() {
        assertThat(tree().roots()).extracting(Message::id).containsExactly(q1.id(), r1.id());
        assertThat(tree().size()).isEqualTo(11);
    }

    @Test
    void thePathRunsFromTheRootToTheLeaf() {
        assertThat(tree().path(a4.id())).extracting(Message::id)
                .containsExactly(q1.id(), a1.id(), q3.id(), a3.id(), q4.id(), a4.id());
        assertThat(tree().path(a1b.id())).extracting(Message::id).containsExactly(q1.id(), a1b.id());
        assertThat(tree().path(UuidV7.generate())).isEmpty();
        assertThat(tree().path(null)).isEmpty();
    }

    @Test
    void siblingsAreBothBranchesAndRegenerations() {
        MessageTree tree = tree();
        assertThat(tree.siblings(q2.id())).extracting(Message::id).containsExactly(q2.id(), q3.id());
        assertThat(tree.siblings(q3.id())).extracting(Message::id).containsExactly(q2.id(), q3.id());
        assertThat(tree.siblings(a1.id())).extracting(Message::id).containsExactly(a1.id(), a1b.id());
        assertThat(tree.siblings(q1.id())).extracting(Message::id).containsExactly(q1.id(), r1.id());
        assertThat(tree.siblings(a4.id())).extracting(Message::id).containsExactly(a4.id());
        assertThat(tree.siblings(UuidV7.generate())).isEmpty();
    }

    @Test
    void theLeafUnderAMessageFollowsTheNewestChildAtEveryFork() {
        MessageTree tree = tree();
        assertThat(tree.leafUnder(a4.id())).isEqualTo(a4.id());
        assertThat(tree.leafUnder(q2.id())).isEqualTo(a2.id());
        assertThat(tree.leafUnder(q3.id())).isEqualTo(a4.id());
        // below q1 the newest answer is the regeneration, which has no follow-up
        assertThat(tree.leafUnder(q1.id())).isEqualTo(a1b.id());
        // below a1 the newest question is the branch
        assertThat(tree.leafUnder(a1.id())).isEqualTo(a4.id());
        assertThat(tree.leafUnder(r1.id())).isEqualTo(ra.id());
    }

    @Test
    void theNewestLeafIsTheLastThingDone() {
        assertThat(tree().newestLeaf()).isEqualTo(ra.id());
        assertThat(new MessageTree(List.of()).newestLeaf()).isNull();
    }
}
