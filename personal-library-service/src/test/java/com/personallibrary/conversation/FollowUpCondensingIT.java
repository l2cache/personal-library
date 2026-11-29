package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;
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
 * A follow-up is searched with a query that stands on its own: one generation call turns the question and the earlier
 * turns into the query; the first question costs no call; a failing call falls back to the typed question and says so.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FollowUpCondensingIT extends AbstractIntegrationTest {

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

    static final String FIRST = "Where do quokkas hop across mudflats near lighthouses?";
    static final String FOLLOW_UP = "and what about the second one?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Condense Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        List<RetrievalLibrary.Sec> sections = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            sections.add(sec("Relevant " + i, Kind.CHAPTER, -1,
                    "Quokkas hop across mudflats near lighthouses, variant " + i + "."));
        }
        for (int i = 0; i < 4; i++) {
            sections.add(sec("Other " + i, Kind.CHAPTER, -1,
                    "Gardens need water and sunlight in summer, variant " + i + " of the garden notes."));
        }
        fixture.seeder.seed(book, 1, false, true, sections);
    }

    private Conversation conversation() {
        return fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.LIBRARY_FIRST, null, "{\"neighbours\":0,\"limit\":3}", false));
    }

    private List<Map<String, Object>> condenseCalls(UUID answer) {
        return jdbc.queryForList("""
                SELECT id, trace_id FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/condense-question'""",
                answer);
    }

    @Test
    void theFirstQuestionIsSearchedAsTypedWithoutACall() {
        Asked asked = fixture.ask(conversation().id(), FIRST);

        MessageSnapshot.SearchQuery search = asked.answer().snapshot().search();
        assertThat(search.source()).isEqualTo(MessageSnapshot.SearchQuery.Source.TYPED);
        assertThat(search.typed()).isEqualTo(FIRST);
        assertThat(search.used()).isEqualTo(FIRST);
        assertThat(search.callId()).isNull();
        assertThat(condenseCalls(asked.answer().id())).isEmpty();
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase)
                .doesNotContain("CONDENSING");
        assertThat(asked.of(AnswerEvent.Passages.class).get(0).search()).isEqualTo(search);
        assertThat(asked.answer().snapshot().promptVersions()).doesNotContainKey("answer/condense-question");
    }

    @Test
    void aFollowUpIsSearchedWithAQueryThatStandsOnItsOwn() {
        Conversation conversation = conversation();
        fixture.ask(conversation.id(), FIRST);

        Asked asked = fixture.ask(conversation.id(), FOLLOW_UP);

        MessageSnapshot.SearchQuery search = asked.answer().snapshot().search();
        assertThat(search.source()).isEqualTo(MessageSnapshot.SearchQuery.Source.CONDENSED);
        assertThat(search.typed()).isEqualTo(FOLLOW_UP);
        assertThat(search.used()).isEqualTo(FIRST + " " + FOLLOW_UP);
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase)
                .containsSequence("CONDENSING", "RETRIEVING", "GENERATING");
        assertThat(asked.of(AnswerEvent.Passages.class).get(0).search()).isEqualTo(search);
        // one call, logged against the answer and its trace; the stored snapshot says which row it is
        List<Map<String, Object>> calls = condenseCalls(asked.answer().id());
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).get("id")).isEqualTo(search.callId());
        assertThat(calls.get(0).get("trace_id")).isEqualTo(asked.answer().traceId());
        assertThat(asked.answer().snapshot().promptVersions()).containsKey("answer/condense-question");
        // the passages are those of the first question, which the typed follow-up shares no word with
        List<String> texts = jdbc.queryForList("SELECT passage->>'text' FROM message_passage WHERE message_id = ?",
                String.class, asked.answer().id());
        assertThat(texts).hasSize(3).allSatisfy(t -> assertThat(t).contains("Quokkas"));
        // what the model answering is shown is the question as typed, with the earlier turns as history
        assertThat(asked.answer().snapshot().search().typed()).isEqualTo(FOLLOW_UP);
        // the stored snapshot reads back the same
        Message stored = conversations.detail(conversation.id()).messages().stream()
                .filter(m -> m.message().id().equals(asked.answer().id())).findFirst().orElseThrow().message();
        assertThat(stored.snapshot().search()).isEqualTo(search);
    }

    @Test
    void whenCondensingFailsTheTypedQuestionIsSearchedAndThatIsRecorded() {
        Conversation conversation = conversation();
        fixture.ask(conversation.id(), FIRST);

        Asked asked = fixture.ask(conversation.id(), FOLLOW_UP + " CONDENSEFAIL");

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        MessageSnapshot.SearchQuery search = asked.answer().snapshot().search();
        assertThat(search.source()).isEqualTo(MessageSnapshot.SearchQuery.Source.FALLBACK);
        assertThat(search.used()).isEqualTo(search.typed());
        assertThat(search.reason()).isEqualTo("MODEL_REQUEST_REJECTED");
        assertThat(asked.of(AnswerEvent.Passages.class).get(0).search()).isEqualTo(search);
    }

    @Test
    void theHistoryFollowsTheBranchTheQuestionIsAskedOn() {
        Conversation conversation = conversation();
        Asked first = fixture.ask(conversation.id(), FIRST);
        fixture.ask(conversation.id(), "Tell me about the gardens and their water.");

        // a question on the first answer follows the first question, not the later one
        Message answer = answers.ask(new AnswerService.Ask(conversation.id(), first.answer().id(), FOLLOW_UP, null,
                null), e -> { });

        assertThat(answer.snapshot().search().used()).isEqualTo(FIRST + " " + FOLLOW_UP);
    }
}
