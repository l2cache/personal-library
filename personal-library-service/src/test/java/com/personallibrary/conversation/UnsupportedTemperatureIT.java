package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.model.Effort;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;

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
 * Model, effort and temperature of a conversation are checked against the model catalog; a temperature the model does
 * not support is not sent and is recorded as ignored, in the message snapshot and in the call log.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnsupportedTemperatureIT extends AbstractIntegrationTest {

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

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Temperature Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
    }

    private Asked ask(ModelSelection model) {
        ConversationSettings settings = ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.LIBRARY_FIRST, model, null, null);
        return fixture.ask(fixture.conversation(settings).id(), "How does the aggregate root guard the boundary?");
    }

    @Test
    void aTemperatureTheModelDoesNotSupportIsRecordedAsIgnoredAndNotSent() {
        Asked asked = ask(new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.3));

        MessageSnapshot.ModelSnapshot model = asked.answer().snapshot().model();
        assertThat(model.vendor()).isEqualTo("anthropic");
        assertThat(model.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(model.temperature()).isEqualTo(0.3);
        assertThat(model.temperatureApplied()).isNull();
        assertThat(model.ignored()).containsKey("temperature");
        assertThat(model.effortApplied()).isEqualTo("high");
        assertThat(model.ignored()).doesNotContainKey("effort");
        // the stub profile answers every call with the stub vendor, which is recorded
        assertThat(model.willAnswer()).isEqualTo("stub/stub");
        assertThat(jdbc.queryForObject("""
                SELECT parameters->>'temperature' FROM llm_call WHERE message_id = ? AND mode = 'STREAM'""",
                String.class, asked.answer().id())).isNull();
        assertThat(jdbc.queryForObject("""
                SELECT parameters->>'effort' FROM llm_call WHERE message_id = ? AND mode = 'STREAM'""",
                String.class, asked.answer().id())).isEqualTo("high");
    }

    @Test
    void aTemperatureTheModelSupportsIsSent() {
        Asked asked = ask(new ModelSelection("stub", "stub", Effort.LOW, 0.7));

        assertThat(asked.answer().snapshot().model().temperatureApplied()).isEqualTo(0.7);
        assertThat(asked.answer().snapshot().model().ignored()).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT parameters->>'temperature' FROM llm_call WHERE message_id = ? AND mode = 'STREAM'""",
                String.class, asked.answer().id())).isEqualTo("0.7");
    }

    @Test
    void anUnsupportedEffortLevelIsMovedToTheNearestOneAndRecorded() {
        Asked asked = ask(new ModelSelection("openai", "gpt-5.5", Effort.MAX, null));

        MessageSnapshot.ModelSnapshot model = asked.answer().snapshot().model();
        assertThat(model.effortApplied()).isEqualTo("xhigh");
        assertThat(model.ignored()).containsKey("effort");
    }

    @Test
    void theDefaultModelIsThePromptsOwnAndItsCapabilitiesApply() {
        Asked asked = ask(null);

        MessageSnapshot.ModelSnapshot model = asked.answer().snapshot().model();
        assertThat(model.vendor()).isEqualTo("anthropic");
        assertThat(model.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(model.ignored()).isEmpty();
    }

    @Test
    void aSelectionThatIsNotInTheCatalogOrIsIncompleteIsRefused() throws Exception {
        String scope = "{\"kind\":\"LIBRARY\"}";
        for (String model : List.of("{\"vendor\":\"anthropic\",\"model\":\"claude-nonesuch\"}",
                "{\"vendor\":\"voyage\",\"model\":\"voyage-4\"}", "{\"vendor\":\"openai\",\"model\":\"gpt-6-luna\"}")) {
            mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"settings\":{\"scope\":" + scope + ",\"model\":" + model + "}}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MODEL_NOT_IN_CATALOG"));
        }
        mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"model\":{\"vendor\":\"anthropic\"}}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MODEL_SELECTION_INVALID"));
        mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"model\":{\"temperature\":3.5}}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TEMPERATURE_INVALID"));
        mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"model\":{\"effort\":\"EXTREME\"}}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MODEL_SELECTION_INVALID"));
    }
}
