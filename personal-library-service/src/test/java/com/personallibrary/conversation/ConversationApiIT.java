package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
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
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The conversation endpoints: create, list, read, change, delete, and what they refuse. */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationApiIT extends AbstractIntegrationTest {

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
    RetrievalLibrary.Seeded seeded;

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Api Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        seeded = fixture.seeder.seed(book, 1, false, true, List.of(
                sec("Part", Kind.PART, -1, "Opening words of the part."),
                sec("Chapter", Kind.CHAPTER, 0, "The aggregate root guards the consistency boundary.")));
    }

    private JsonNode create(String body, int expected) throws Exception {
        return fixture.library.post("/api/conversations", body, expected);
    }

    @Test
    void aNewConversationHasTheDefaultSettingsWrittenOut() throws Exception {
        JsonNode created = create("{}", 201);

        JsonNode settings = created.get("settings");
        assertThat(settings.get("grounding").asText()).isEqualTo("STRICT_LIBRARY");
        assertThat(settings.get("scope").get("kind").asText()).isEqualTo("LIBRARY");
        assertThat(created.get("title").isNull()).isTrue();
        assertThat(created.get("activeLeafId").isNull()).isTrue();
        JsonNode detail = fixture.library.get("/api/conversations/" + created.get("id").asText());
        assertThat(detail.get("messages")).isEmpty();
        JsonNode list = fixture.library.get("/api/conversations");
        assertThat(list.get("items").findValuesAsString("id")).contains(created.get("id").asText());
    }

    @Test
    void settingsAreMergedAndCheckedWhenTheyAreChanged() throws Exception {
        JsonNode created = create("{\"title\":\"  My   questions \",\"settings\":{\"grounding\":\"GENERAL\"}}", 201);
        String id = created.get("id").asText();
        assertThat(created.get("title").asText()).isEqualTo("My questions");

        JsonNode changed = fixture.library.patchJson("/api/conversations/" + id,
                "{\"settings\":{\"scope\":{\"kind\":\"BOOK\",\"bookId\":\"" + book + "\"}}}", 200);

        assertThat(changed.get("settings").get("grounding").asText()).isEqualTo("GENERAL");
        assertThat(changed.get("settings").get("scope").get("bookId").asText()).isEqualTo(book.toString());
        assertThat(changed.get("title").asText()).isEqualTo("My questions");
        JsonNode renamed = fixture.library.patchJson("/api/conversations/" + id, "{\"title\":\"Renamed\"}", 200);
        assertThat(renamed.get("title").asText()).isEqualTo("Renamed");
        assertThat(renamed.get("settings").get("grounding").asText()).isEqualTo("GENERAL");

        mvc.perform(patch("/api/conversations/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"scope\":{\"kind\":\"SELECTED_BOOKS\",\"bookIds\":[]}}}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SCOPE_INVALID"));
        mvc.perform(patch("/api/conversations/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"retrieval\":{\"limit\":0}}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RETRIEVAL_SETTINGS_INVALID"));
        mvc.perform(patch("/api/conversations/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"grounding\":\"LOOSE\"}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONVERSATION_SETTINGS_INVALID"));
        mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"scope\":{\"kind\":\"SHELF\"}}}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SCOPE_INVALID"));
        assertThat(fixture.library.get("/api/conversations/" + id).get("conversation").get("settings").get("scope")
                .get("kind").asText()).isEqualTo("BOOK");
    }

    @Test
    void aSectionScopeIsStoredWithItsLocator() throws Exception {
        UUID chapter = seeded.sectionIds().get(1);

        JsonNode created = create("{\"settings\":{\"scope\":{\"kind\":\"SECTION\",\"bookId\":\"" + book
                + "\",\"sectionId\":\"" + chapter + "\"}}}", 201);

        JsonNode scope = created.get("settings").get("scope");
        assertThat(scope.get("sectionId").asText()).isEqualTo(chapter.toString());
        assertThat(scope.get("locator").get("path").findValuesAsString("path")).isNotNull();
        assertThat(scope.get("locator").get("path")).hasSize(2);
        assertThat(scope.get("locator").get("path").get(1).asText()).isEqualTo("Chapter");
        create("{\"settings\":{\"scope\":{\"kind\":\"SECTION\",\"bookId\":\"" + book + "\",\"sectionId\":\""
                + UUID.randomUUID() + "\"}}}", 400);
    }

    @Test
    void theDefaultsNameTheModelEachIntentAnswersWithAndWhereTheFilterRuns() throws Exception {
        JsonNode defaults = fixture.library.get("/api/conversation-defaults");

        assertThat(defaults.get("grounding").asText()).isEqualTo("STRICT_LIBRARY");
        JsonNode answer = null;
        for (JsonNode model : defaults.get("models")) {
            if (model.get("intent").asText().equals("ANSWER")) {
                answer = model;
            }
        }
        assertThat(answer).isNotNull();
        assertThat(answer.get("vendor").asText()).isEqualTo("anthropic");
        assertThat(answer.get("model").asText()).isEqualTo("claude-sonnet-5-5");
        assertThat(defaults.get("models")).hasSize(com.personallibrary.conversation.Intent.values().length);
        for (JsonNode grounding : defaults.get("groundings")) {
            assertThat(grounding.get("relevanceFilter").asBoolean())
                    .as(grounding.get("mode").asText()).isEqualTo(grounding.get("mode").asText().equals("STRICT_LIBRARY"));
        }
    }

    @Test
    void unknownConversationsAndCitationsAreNotFound() throws Exception {
        UUID unknown = UUID.randomUUID();

        mvc.perform(get("/api/conversations/" + unknown)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"));
        mvc.perform(patch("/api/conversations/" + unknown).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/conversations/" + unknown)).andExpect(status().isNotFound());
        mvc.perform(get("/api/citations/" + unknown)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CITATION_NOT_FOUND"));
    }

    @Test
    void deletingAConversationRemovesItsMessagesAndCitations() throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(
                new com.personallibrary.retrieval.SourceScope.OneBook(book), GroundingMode.LIBRARY_FIRST));
        var asked = fixture.ask(conversation.id(), "How does the aggregate root guard the boundary?");
        UUID citation = asked.done().citations().get(0).id();

        mvc.perform(delete("/api/conversations/" + conversation.id())).andExpect(status().isNoContent());

        mvc.perform(get("/api/conversations/" + conversation.id())).andExpect(status().isNotFound());
        mvc.perform(get("/api/citations/" + citation)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message WHERE conversation_id = ?", Integer.class,
                conversation.id())).isZero();
    }

    @Test
    void theListShowsHowManyQuestionsEachConversationHas() throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(
                new com.personallibrary.retrieval.SourceScope.OneBook(book), GroundingMode.LIBRARY_FIRST));
        fixture.ask(conversation.id(), "How does the aggregate root guard the boundary?");
        fixture.ask(conversation.id(), "And what does a repository do?");

        JsonNode item = null;
        for (JsonNode candidate : fixture.library.get("/api/conversations").get("items")) {
            if (candidate.get("id").asText().equals(conversation.id().toString())) {
                item = candidate;
            }
        }

        assertThat(item).isNotNull();
        assertThat(item.get("questions").asInt()).isEqualTo(2);
        assertThat(item.get("grounding").asText()).isEqualTo("LIBRARY_FIRST");
        assertThat(item.get("scopeKind").asText()).isEqualTo("BOOK");
        assertThat(item.get("title").asText()).contains("How does the aggregate root");
    }
}
