package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * A stored answer is final. A reader that goes away while the last events of a complete answer are sent, or an event that
 * cannot be sent, does not turn the complete answer into a cancelled or failed one or wipe what it stored.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnswerFinalityIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    ConversationService conversations;
    @Autowired
    AnswerService answers;
    @Autowired
    ConversationStore store;

    ConversationFixture fixture;
    UUID book;

    static final String QUESTION = "How does the aggregate root guard the consistency boundary? KEEPME";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Finality Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
    }

    private Conversation conversation() {
        return fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY, null, null, false));
    }

    private Message askWithReaderThatLeavesAt(Conversation conversation, Class<? extends AnswerEvent> leavesAt,
            List<AnswerEvent> received) {
        return answers.ask(new AnswerService.Ask(conversation.id(), null, QUESTION, null, null), event -> {
            if (leavesAt.isInstance(event)) {
                throw new ClientDisconnectedException(new java.io.IOException("the reader went away"));
            }
            received.add(event);
        });
    }

    @Test
    void aReaderThatLeavesOnTheFirstCitationDoesNotChangeTheCompleteAnswer() {
        Conversation conversation = conversation();
        List<AnswerEvent> received = new ArrayList<>();

        Message answer = askWithReaderThatLeavesAt(conversation, AnswerEvent.CitationMade.class, received);

        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(answer.errorCode()).isNull();
        assertThat(answer.content()).contains("[P1]");
        // the flag that survived the repair pass is still stored
        assertThat(answer.unsupportedClaims()).hasSize(1);
        assertThat(answer.report().support().repaired()).isTrue();
        assertThat(answer.completedAt()).isNotNull();
        assertThat(received).noneMatch(e -> e instanceof AnswerEvent.Done || e instanceof AnswerEvent.Failed);
        assertThat(conversations.get(conversation.id()).activeLeafId()).isEqualTo(answer.id());
        assertThat(conversations.detail(conversation.id()).messages().stream()
                .filter(m -> m.message().id().equals(answer.id())).findFirst().orElseThrow().citations()).isNotEmpty();
    }

    @Test
    void aFailureWhileSendingTheDoneEventDoesNotFailTheCompleteAnswer() {
        Conversation conversation = conversation();
        List<AnswerEvent> received = new ArrayList<>();

        Message answer = answers.ask(new AnswerService.Ask(conversation.id(), null, QUESTION, null, null), event -> {
            if (event instanceof AnswerEvent.Done) {
                throw new IllegalStateException("the emitter is closed");
            }
            received.add(event);
        });

        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(answer.unsupportedClaims()).hasSize(1);
        assertThat(received).noneMatch(e -> e instanceof AnswerEvent.Failed);
        assertThat(conversations.get(conversation.id()).activeLeafId()).isEqualTo(answer.id());
    }

    @Test
    void anAnswerThatEndedCannotBeEndedAgain() {
        Conversation conversation = conversation();
        Message answer = fixture.ask(conversation.id(), QUESTION).answer();

        boolean changed = store.finishAnswer(answer.id(), Message.Status.CANCELLED, "something else", List.of(), null,
                null, "CANCELLED", "late");

        assertThat(changed).isFalse();
        Message stored = store.findMessage(answer.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(stored.content()).isEqualTo(answer.content());
        assertThat(stored.unsupportedClaims()).hasSize(1);
    }

    @Test
    void aReaderThatLeavesWhileTheAnswerIsWrittenStillCancelsIt() {
        Conversation conversation = conversation();
        List<AnswerEvent> received = new ArrayList<>();

        Message answer = askWithReaderThatLeavesAt(conversation, AnswerEvent.Delta.class, received);

        assertThat(answer.status()).isEqualTo(Message.Status.CANCELLED);
        assertThat(answer.errorCode()).isEqualTo("CANCELLED");
        assertThat(conversations.get(conversation.id()).activeLeafId()).isEqualTo(answer.id());
    }
}
