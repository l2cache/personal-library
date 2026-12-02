package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A question end to end on the stub vendor: the events in order, the message, passages and citations that are stored,
 * the call log linked to the message and its trace, the same over HTTP as server-sent events, and the follow-up that
 * keeps its context and its scope.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AskQuestionIT extends AbstractIntegrationTest {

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
    String u = String.valueOf(System.nanoTime());
    UUID design;
    UUID garden;

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        design = fixture.library.upload("Aggregate Design " + u, List.of("Alice Author"), List.of());
        garden = fixture.library.upload("Garden Notes " + u, List.of("Bob Writer"), List.of());
        fixture.seeder.seed(design, 1, false, true, List.of(
                sec("Aggregates", Kind.CHAPTER, -1,
                        "The aggregate root guards the consistency boundary of the aggregate. Outside objects hold"
                                + " references only to the root.",
                        "A repository loads and stores whole aggregates, one root at a time.")));
        fixture.seeder.seed(garden, 1, false, false, List.of(
                sec("Summer", Kind.CHAPTER, -1, "Tomatoes need sunlight and water in summer.")));
    }

    private SourceScope both() {
        return new SourceScope.SelectedBooks(List.of(design, garden));
    }

    @Test
    void streamsTheAnswerInOrderAndStoresMessagePassagesAndCitations() throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(both(), GroundingMode.STRICT_LIBRARY));

        Asked asked = fixture.ask(conversation.id(), "How does the aggregate root guard the consistency boundary?");

        assertThat(asked.sequence()).containsExactly("message", "status", "passages", "status", "delta", "status",
                "citation", "done");
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase)
                .containsExactly("RETRIEVING", "GENERATING", "CHECKING");
        AnswerEvent.Done done = asked.done();
        assertThat(done.content()).isEqualTo(asked.streamed());
        assertThat(done.citations()).isNotEmpty();
        assertThat(asked.of(AnswerEvent.CitationMade.class)).extracting(c -> c.citation().id())
                .containsExactlyElementsOf(done.citations().stream().map(Citation::id).toList());
        assertThat(done.unsupportedClaims()).isEmpty();

        // the stored message tree
        JsonNode detail = library("/api/conversations/" + conversation.id());
        JsonNode messages = detail.get("messages");
        assertThat(messages).hasSize(2);
        JsonNode question = messages.get(0).get("message");
        JsonNode answer = messages.get(1).get("message");
        assertThat(question.get("role").asText()).isEqualTo("USER");
        assertThat(question.get("intent").asText()).isEqualTo("ANSWER");
        assertThat(answer.get("role").asText()).isEqualTo("ASSISTANT");
        assertThat(answer.get("parentId").asText()).isEqualTo(question.get("id").asText());
        assertThat(answer.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(answer.get("content").asText()).isEqualTo(done.content());
        assertThat(detail.get("conversation").get("activeLeafId").asText()).isEqualTo(answer.get("id").asText());
        assertThat(detail.get("conversation").get("title").asText()).contains("How does the aggregate root");

        // the passages the model was given, labelled, and the citations of its markers
        JsonNode passages = messages.get(1).get("passages");
        assertThat(passages).isNotEmpty();
        assertThat(passages.get(0).get("label").asText()).isEqualTo("P1");
        JsonNode citations = messages.get(1).get("citations");
        assertThat(citations).hasSameSizeAs(done.citations());
        JsonNode first = citations.get(0);
        assertThat(first.get("title").asText()).isEqualTo("Aggregate Design " + u);
        assertThat(first.get("authors").get(0).asText()).isEqualTo("Alice Author");
        assertThat(first.get("chapterTitle").asText()).isEqualTo("Aggregates");
        assertThat(first.get("pdfPage").asInt()).isEqualTo(1);
        assertThat(first.get("printedPage").asText()).isEqualTo("11");
        assertThat(first.get("excerpt").asText()).contains("aggregate root guards the consistency boundary");
        assertThat(first.get("readerPath").asText()).startsWith("/books/" + design + "/read?page=1&citation="
                + first.get("id").asText() + "&hl=");

        // the snapshot: scope resolved to books, grounding, model, prompt versions
        JsonNode snapshot = answer.get("snapshot");
        assertThat(snapshot.get("grounding").asText()).isEqualTo("STRICT_LIBRARY");
        assertThat(snapshot.get("scope").get("bookCount").asInt()).isEqualTo(2);
        assertThat(snapshot.get("scope").get("books").findValuesAsString("title"))
                .contains("Aggregate Design " + u, "Garden Notes " + u);
        assertThat(snapshot.get("promptVersions").get("answer/answer").asInt()).isEqualTo(5);
        assertThat(snapshot.get("answer").get("vendor").asText()).isEqualTo("stub");
        assertThat(snapshot.get("retrieval").get("relevance").get("enabled").asBoolean()).isTrue();

        // the call log: every call of the question is linked to the answer message and one trace
        UUID answerId = UUID.fromString(answer.get("id").asText());
        UUID trace = UUID.fromString(answer.get("traceId").asText());
        List<Map<String, Object>> calls = jdbc.queryForList("""
                SELECT purpose, mode, prompt_id, message_id, conversation_id, parent_call_id, id
                FROM llm_call WHERE trace_id = ? ORDER BY started_at""", trace);
        assertThat(calls).isNotEmpty().allSatisfy(call -> {
            assertThat(call.get("message_id")).isEqualTo(answerId);
            assertThat(call.get("conversation_id")).isEqualTo(conversation.id());
        });
        assertThat(calls).extracting(c -> c.get("mode")).contains("EMBEDDING", "DECISION", "STREAM");
        assertThat(calls).filteredOn(c -> "answer/passage-relevance".equals(c.get("prompt_id"))).isNotEmpty();
        assertThat(calls).filteredOn(c -> "answer/claim-support".equals(c.get("prompt_id")))
                .allSatisfy(c -> assertThat(c.get("mode")).isEqualTo("DECISION"));
        Map<String, Object> generation = calls.stream().filter(c -> "answer/answer".equals(c.get("prompt_id")))
                .findFirst().orElseThrow();
        assertThat(generation.get("mode")).isEqualTo("STREAM");
        assertThat(snapshot.get("answer").get("callId").asText()).isEqualTo(generation.get("id").toString());
        assertThat(calls.stream().filter(c -> "answer/claim-support".equals(c.get("prompt_id")))
                .map(c -> c.get("parent_call_id")).toList()).containsOnly(generation.get("id"));
    }

    @Test
    void theAnswerArrivesAsServerSentEventsOverHttp() throws Exception {
        UUID id = UUID.fromString(create(json.writeValueAsString(Map.of("settings",
                ConversationFixture.settings(new SourceScope.OneBook(design), GroundingMode.STRICT_LIBRARY))))
                .get("id").asText());

        MvcResult started = mvc.perform(post("/api/conversations/" + id + "/messages")
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        // another wording than the first test (the same long words, so the stub judges alike): the relevance filter remembers its verdicts per question, and the first test
                        // counts the decision calls of its own question
                        .content("{\"text\":\"Why does the aggregate root guard the consistency boundary?\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        started.getAsyncResult(60_000);
        MvcResult finished = mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn();

        String body = finished.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        List<String> names = body.lines().filter(l -> l.startsWith("event:")).map(l -> l.substring(6).strip()).toList();
        assertThat(names.get(0)).isEqualTo("message");
        assertThat(names).contains("passages", "delta", "citation").endsWith("done");
        String data = body.lines().filter(l -> l.startsWith("data:")).reduce((a, b) -> b).orElseThrow().substring(5);
        JsonNode done = json.readTree(data);
        assertThat(done.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(done.get("citations").get(0).get("readerPath").asText()).contains("/read?page=1&citation=");
    }

    @Test
    void aMalformedRequestIsRefusedBeforeAnyStreamStarts() throws Exception {
        UUID id = UUID.fromString(create("{}").get("id").asText());

        mvc.perform(post("/api/conversations/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"   \"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/conversations/" + UUID.randomUUID() + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"a question\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"a question\",\"parentId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"a question\",\"settings\":{\"grounding\":\"WHATEVER\"}}"))
                .andExpect(status().isBadRequest());
        assertThat(library("/api/conversations/" + id).get("messages")).isEmpty();
    }

    @Test
    void aFollowUpKeepsTheConversationAndItsStoredScope() throws Exception {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(garden), GroundingMode.STRICT_LIBRARY));

        Asked first = fixture.ask(conversation.id(), "What do tomatoes need in summer?");
        Asked second = fixture.ask(conversation.id(), "And what about their water?");

        assertThat(second.answer().parentId()).isNotNull();
        UUID secondQuestion = second.answer().parentId();
        assertThat(conversations.detail(conversation.id()).messages()).extracting(v -> v.message().id())
                .contains(first.answer().id(), secondQuestion, second.answer().id());
        assertThat(conversations.detail(conversation.id()).messages().stream()
                .filter(v -> v.message().id().equals(secondQuestion)).findFirst().orElseThrow().message().parentId())
                .isEqualTo(first.answer().id());
        // the second question was asked in the stored scope: only the garden book was consulted
        assertThat(second.answer().snapshot().scope().books()).extracting(b -> b.bookId()).containsExactly(garden);
        assertThat(second.of(AnswerEvent.Passages.class).get(0).passages())
                .allSatisfy(p -> assertThat(p.book().id()).isEqualTo(garden));
        // and the model received the earlier turns
        Object history = jdbc.queryForObject("""
                SELECT request->'variables' FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/answer'""",
                Object.class, second.answer().id());
        assertThat(String.valueOf(history)).contains("history");
        assertThat(jdbc.queryForObject("""
                SELECT request->>'user' FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/answer'""",
                String.class, second.answer().id())).contains("What do tomatoes need in summer?");
    }

    @Test
    void anUnusableScopeFailsAStrictAnswerAndKeepsTheQuestion() {
        UUID noBook = UUID.randomUUID();
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(noBook), GroundingMode.STRICT_LIBRARY));

        Asked asked = fixture.ask(conversation.id(), "Anything?");

        assertThat(asked.answer().status()).isEqualTo(Message.Status.FAILED);
        assertThat(asked.answer().errorCode()).isEqualTo("SCOPE_UNUSABLE");
        assertThat(asked.sequence()).containsExactly("message", "status", "error");
        assertThat(conversations.detail(conversation.id()).messages()).hasSize(2);
        assertThat(conversations.get(conversation.id()).activeLeafId()).isEqualTo(asked.answer().id());
    }

    @Test
    void aReaderThatGoesAwayCancelsTheAnswerAndKeepsWhatWasWritten() {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(design), GroundingMode.LIBRARY_FIRST));
        int[] deltas = {0};

        Message answer = answers.ask(new AnswerService.Ask(conversation.id(), null, "How does the aggregate root work?",
                null, null), event -> {
                    if (event instanceof AnswerEvent.Delta && ++deltas[0] == 3) {
                        throw new ClientDisconnectedException(new java.io.IOException("gone"));
                    }
                });

        assertThat(answer.status()).isEqualTo(Message.Status.CANCELLED);
        assertThat(answer.errorCode()).isEqualTo("CANCELLED");
        assertThat(answer.content()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT status FROM llm_call WHERE message_id = ? AND mode = 'STREAM'",
                String.class, answer.id())).isEqualTo("CANCELLED");
    }

    @Test
    void anAnswerLeftStreamingByARestartIsFailed() {
        Conversation conversation = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(design), GroundingMode.LIBRARY_FIRST));
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO message (id, conversation_id, role, status, content) VALUES (?, ?, 'ASSISTANT', 'STREAMING', 'part')""",
                id, conversation.id());

        assertThat(store.failInterrupted()).isGreaterThanOrEqualTo(1);

        assertThat(jdbc.queryForMap("SELECT status, error_code FROM message WHERE id = ?", id))
                .containsEntry("status", "FAILED").containsEntry("error_code", "INTERRUPTED");
    }

    // ----- helpers

    private JsonNode create(String body) throws Exception {
        return json.readTree(mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private JsonNode library(String url) throws Exception {
        return fixture.library.get(url);
    }
}
