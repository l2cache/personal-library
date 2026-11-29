package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.Effort;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * One question at a time per conversation, settings that change only where the owner changes them, model selections
 * that merge part by part, and stored settings that are never guessed.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationConcurrencyIT extends AbstractIntegrationTest {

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
    UUID book;

    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Concurrency Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
    }

    private static ConversationSettings onlyModel(ModelSelection model) {
        return new ConversationSettings(null, null, null, model, null, null);
    }

    private Conversation conversation() {
        return fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.LIBRARY_FIRST));
    }

    @Test
    void aQuestionWhileTheConversationIsStillAnsweringIsRefused() throws Exception {
        Conversation conversation = conversation();
        AnswerService.Pending first = answers.start(new AnswerService.Ask(conversation.id(), null, QUESTION, null, null));

        assertThatThrownBy(() -> answers.start(new AnswerService.Ask(conversation.id(), null, "Another?", null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("ANSWER_IN_PROGRESS");
                    assertThat(e.status().value()).isEqualTo(409);
                });
        mvc.perform(post("/api/conversations/" + conversation.id() + "/messages")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"text\":\"Another one?\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ANSWER_IN_PROGRESS"));
        // nothing of the refused questions was stored
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message WHERE conversation_id = ?", Integer.class,
                conversation.id())).isEqualTo(2);

        Message answer = first.run(event -> { });
        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        AnswerService.Pending next = answers.start(new AnswerService.Ask(conversation.id(), null, "And now?", null, null));
        assertThat(next.answerId()).isNotNull();
        next.run(event -> { });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message WHERE conversation_id = ?", Integer.class,
                conversation.id())).isEqualTo(4);
    }

    @Test
    void theParentIsTheLeafAtTheMomentTheConversationIsLocked() {
        Conversation conversation = conversation();
        Message answer = fixture.ask(conversation.id(), QUESTION).answer();

        AnswerService.Pending next = answers.start(new AnswerService.Ask(conversation.id(), null, "Next?", null, null));

        UUID parent = jdbc.queryForObject("SELECT parent_id FROM message WHERE id = ?", UUID.class, next.questionId());
        assertThat(parent).isEqualTo(answer.id());
        next.run(event -> { });
    }

    @Test
    void aFailedAnswerDoesNotChangeTheConversationsSettings() {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY));
        // an override that cannot be answered: the scope's book does not exist, in a mode that needs the books
        ConversationSettings override = ConversationFixture.settings(new SourceScope.OneBook(UUID.randomUUID()),
                GroundingMode.LIBRARY_FIRST);

        var asked = fixture.ask(conversation.id(), QUESTION, override, null);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.FAILED);
        assertThat(asked.answer().snapshot().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        Conversation after = conversations.get(conversation.id());
        assertThat(after.settings().grounding()).isEqualTo(GroundingMode.STRICT_LIBRARY);
        assertThat(after.settings().scope()).isEqualTo(new SourceScope.OneBook(book).document());
    }

    @Test
    void aPartialModelOverrideKeepsWhatItDoesNotName() throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.LIBRARY_FIRST, new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, null),
                null, null));

        // only a temperature: the vendor, the model and the effort stay
        Conversation changed = conversations.update(conversation.id(), null, onlyModel(new ModelSelection(null, null, null, 0.4)));
        assertThat(changed.settings().model()).isEqualTo(
                new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.4));
        assertThat(changed.settings().scope()).isEqualTo(new SourceScope.OneBook(book).document());

        // only an effort
        Conversation effort = conversations.update(conversation.id(), null, onlyModel(new ModelSelection(null, null, Effort.LOW, null)));
        assertThat(effort.settings().model()).isEqualTo(
                new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.LOW, 0.4));

        // naming a model replaces vendor and model together
        Conversation named = conversations.update(conversation.id(), null, onlyModel(new ModelSelection("openai", "gpt-5.5", null, null)));
        assertThat(named.settings().model()).isEqualTo(new ModelSelection("openai", "gpt-5.5", Effort.LOW, 0.4));

        // an empty selection resets to the prompt's own model
        mvc.perform(patch("/api/conversations/" + conversation.id()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"model\":{}}}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.model.vendor").doesNotExist())
                .andExpect(jsonPath("$.settings.model.temperature").doesNotExist());
        assertThat(conversations.get(conversation.id()).settings().model()).isEqualTo(ModelSelection.DEFAULT);

        // a question may override one part for itself
        conversations.update(conversation.id(), null, onlyModel(new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, null)));
        var asked = fixture.ask(conversation.id(), QUESTION, onlyModel(new ModelSelection(null, null, Effort.LOW, null)), null);
        assertThat(asked.answer().snapshot().model().model()).isEqualTo("claude-sonnet-5-5");
        assertThat(asked.answer().snapshot().model().effort()).isEqualTo("low");
        assertThat(conversations.get(conversation.id()).settings().model().effort()).isEqualTo(Effort.HIGH);
    }

    @Test
    void settingsThatCannotBeReadAreAnErrorNotTheDefaults() throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY));
        jdbc.update("UPDATE conversation SET settings = CAST(? AS jsonb) WHERE id = ?",
                "{\"scope\":{\"kind\":\"BOOK\",\"bookId\":\"not-a-uuid\"},\"grounding\":\"STRICT_LIBRARY\"}",
                conversation.id());

        mvc.perform(get("/api/conversations/" + conversation.id())).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("CONVERSATION_SETTINGS_CORRUPT"));
        mvc.perform(post("/api/conversations/" + conversation.id() + "/messages")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"text\":\"" + QUESTION + "\"}")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("CONVERSATION_SETTINGS_CORRUPT"));
        // nothing was asked and nothing was widened to the whole library
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message WHERE conversation_id = ?", Integer.class,
                conversation.id())).isZero();
        // the list still shows it (it reads columns, not the settings), and it can be deleted
        mvc.perform(get("/api/conversations")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + conversation.id() + "')]").isNotEmpty());
        mvc.perform(delete("/api/conversations/" + conversation.id())).andExpect(status().isNoContent());
    }
}
