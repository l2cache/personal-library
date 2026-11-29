package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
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
 * The scope (which books) and the grounding mode (how far an answer may leave them) are chosen independently: every
 * mode works in every scope, the scope limits the passages whatever the mode, and the mode decides what is marked as
 * general knowledge and whether the claims are checked.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScopeAndModeIndependenceIT extends AbstractIntegrationTest {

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

    ConversationFixture fixture;
    String u = String.valueOf(System.nanoTime());
    UUID first;
    UUID second;
    UUID third;

    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        first = fixture.library.upload("First Design " + u, List.of("Alice Author"), List.of());
        second = fixture.library.upload("Second Design " + u, List.of("Bob Writer"), List.of());
        third = fixture.library.upload("Third Design " + u, List.of("Carol Cook"), List.of());
        fixture.seeder.seed(first, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
        fixture.seeder.seed(second, 1, false, true, List.of(sec("Boundaries", Kind.CHAPTER, -1,
                "Consistency boundaries keep the aggregate root in charge of its invariants.")));
        fixture.seeder.seed(third, 1, false, true, List.of(sec("Other", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary, said the third book too.")));
    }

    private static Set<UUID> books(Asked asked) {
        return asked.of(AnswerEvent.Passages.class).get(0).passages().stream().map(p -> p.book().id())
                .collect(Collectors.toSet());
    }

    @Test
    void selectedBooksInStrictModeUseOnlyThoseBooks() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(first, second));
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(scope, GroundingMode.STRICT_LIBRARY));

        Asked asked = fixture.ask(conversation.id(), QUESTION);

        assertThat(books(asked)).isNotEmpty().isSubsetOf(Set.of(first, second)).doesNotContain(third);
        assertThat(asked.done().citations()).isNotEmpty()
                .allSatisfy(c -> assertThat(c.bookId()).isIn(first, second));
        assertThat(asked.answer().snapshot().scope().books()).extracting(b -> b.bookId())
                .containsExactlyInAnyOrder(first, second);
        assertThat(asked.done().content()).doesNotContain("<gk>");
        assertThat(asked.names()).contains("status");
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase).contains("CHECKING");
    }

    @Test
    void theLibraryInGeneralModeMarksGeneralKnowledgeAndDoesNotCheckClaims() {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.Library(), GroundingMode.GENERAL));

        Asked asked = fixture.ask(conversation.id(), QUESTION);

        assertThat(asked.done().content()).contains("<gk>").contains("</gk>");
        assertThat(asked.done().content()).containsPattern("\\[P\\d+\\]");
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase)
                .containsExactly("RETRIEVING", "GENERATING");
        assertThat(asked.answer().report().support()).isNull();
        // general mode runs no claim check and, by default, no relevance filter
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE message_id = ? AND mode = 'DECISION'""", Integer.class,
                asked.answer().id())).isZero();
        assertThat(asked.answer().snapshot().retrieval().relevance().enabled()).isFalse();
    }

    @Test
    void libraryFirstPutsGeneralKnowledgeAfterWhatTheBooksSay() {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(
                new SourceScope.SelectedBooks(List.of(first, second, third)), GroundingMode.LIBRARY_FIRST));

        Asked asked = fixture.ask(conversation.id(), QUESTION);

        String content = asked.done().content();
        assertThat(content.indexOf("[P1]")).isLessThan(content.indexOf("<gk>"));
        assertThat(asked.done().citations()).isNotEmpty();
    }

    @Test
    void everyModeInOneScopeConsultsTheSameBooks() {
        SourceScope scope = new SourceScope.OneBook(second);
        for (GroundingMode mode : GroundingMode.values()) {
            Conversation conversation = fixture.conversation(ConversationFixture.settings(scope, mode));

            Asked asked = fixture.ask(conversation.id(), QUESTION);

            assertThat(books(asked)).as(mode.name()).containsExactly(second);
            assertThat(asked.answer().snapshot().grounding()).isEqualTo(mode);
            assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        }
    }

    @Test
    void aMessageCanChangeTheGroundingAndTheScopeForItselfOnly() {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(first), GroundingMode.STRICT_LIBRARY));

        Asked asked = fixture.ask(conversation.id(), QUESTION,
                ConversationFixture.settings(new SourceScope.OneBook(third), GroundingMode.LIBRARY_FIRST), null);
        Asked next = fixture.ask(conversation.id(), QUESTION);

        assertThat(books(asked)).containsExactly(third);
        assertThat(asked.answer().snapshot().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        // the override belonged to that answer: the conversation's own settings were not touched
        assertThat(books(next)).containsExactly(first);
        assertThat(next.answer().snapshot().grounding()).isEqualTo(GroundingMode.STRICT_LIBRARY);
        assertThat(conversations.get(conversation.id()).settings().grounding()).isEqualTo(GroundingMode.STRICT_LIBRARY);
        assertThat(conversations.get(conversation.id()).settings().scope())
                .isEqualTo(new SourceScope.OneBook(first).document());
        // a change of the conversation is a change of the conversation
        conversations.update(conversation.id(), null,
                ConversationFixture.settings(new SourceScope.OneBook(third), GroundingMode.LIBRARY_FIRST));
        Asked after = fixture.ask(conversation.id(), QUESTION);
        assertThat(books(after)).containsExactly(third);
        assertThat(after.answer().snapshot().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        // the earlier snapshots are unchanged
        assertThat(next.answer().snapshot().grounding()).isEqualTo(GroundingMode.STRICT_LIBRARY);
    }

    @Test
    void generalModeStillAnswersWhenTheScopeCannotBeUsed() {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(
                new SourceScope.OneBook(UUID.randomUUID()), GroundingMode.GENERAL));

        Asked asked = fixture.ask(conversation.id(), QUESTION);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().report().outcome().name()).isEqualTo("SCOPE_UNUSABLE");
        assertThat(asked.of(AnswerEvent.Passages.class).get(0).passages()).isEmpty();
        assertThat(asked.done().content()).contains("<gk>");
        assertThat(asked.done().citations()).isEmpty();
        assertThat(asked.answer().snapshot().scope().usable()).isFalse();
    }

    @Test
    void theExplainIntentUsesItsOwnPrompt() {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(first), GroundingMode.STRICT_LIBRARY));

        Asked asked = fixture.ask(conversation.id(), QUESTION, null, Intent.EXPLAIN);

        assertThat(asked.done().content()).startsWith("In plain words");
        assertThat(asked.answer().snapshot().intent()).isEqualTo(Intent.EXPLAIN);
        assertThat(jdbc.queryForObject("SELECT prompt_id FROM llm_call WHERE message_id = ? AND mode = 'STREAM'",
                String.class, asked.answer().id())).isEqualTo("answer/explain");
    }
}
