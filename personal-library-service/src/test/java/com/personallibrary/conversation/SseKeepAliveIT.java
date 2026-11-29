package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * While the answer is silent (the claim check takes a moment) the stream carries comment frames, so that a proxy does not
 * close an idle connection; the frames come between the events and the stream still ends with {@code done}.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = "pl.conversation.keep-alive-ms=100")
class SseKeepAliveIT extends AbstractIntegrationTest {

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
        book = fixture.library.upload("Keep Alive Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
    }

    private String stream(String question) throws Exception {
        Conversation conversation = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY, null, null, false));
        MvcResult started = mvc.perform(post("/api/conversations/" + conversation.id() + "/messages")
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{\"text\":\"" + question + "\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        started.getAsyncResult(60_000);
        MvcResult finished = mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn();
        return finished.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void aSilentPhaseIsFilledWithCommentFrames() throws Exception {
        String body = stream("How does the aggregate root guard the consistency boundary? SLOWCHECK");

        assertThat(body.lines().filter(l -> l.startsWith(":keep-alive")).count()).isGreaterThanOrEqualTo(2);
        List<String> names = body.lines().filter(l -> l.startsWith("event:")).map(l -> l.substring(6).strip()).toList();
        assertThat(names.get(0)).isEqualTo("message");
        assertThat(names).endsWith("done");
        // a comment frame is a line of its own, never inside an event's data
        assertThat(body.lines().filter(l -> l.startsWith("data:")).allMatch(l -> !l.contains("keep-alive"))).isTrue();
    }
}
