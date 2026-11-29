package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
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
 * The relevance filter of a conversation: on by default in strict grounding, configurable per conversation, never
 * leaving fewer than three passages. The stub decision gives a passage 0.10 plus 0.85 times the share of the question's
 * words (four letters or more) that it contains; the decision file accepts from 0.60.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PassageRelevanceFilterIT extends AbstractIntegrationTest {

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

    static final String NO_NEIGHBOURS = "{\"neighbours\":0,\"limit\":10}";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Filter Book " + System.nanoTime(), List.of("Alice Author"), List.of());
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

    private Asked ask(GroundingMode mode, Boolean relevanceFilter, String question) {
        ConversationSettings settings = ConversationFixture.settings(new SourceScope.OneBook(book), mode, null,
                NO_NEIGHBOURS, relevanceFilter);
        return fixture.ask(fixture.conversation(settings).id(), question);
    }

    @Test
    void strictModeDropsPassagesThatDoNotBearOnTheQuestion() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, null, "Where do quokkas hop across mudflats near lighthouses?");

        List<PassageView> passages = asked.of(AnswerEvent.Passages.class).get(0).passages();
        assertThat(passages).hasSize(4).allSatisfy(p -> assertThat(p.relevance()).isGreaterThanOrEqualTo(0.6));
        assertThat(asked.answer().report().relevance().requested()).isTrue();
        assertThat(asked.answer().report().relevance().applied()).isTrue();
        assertThat(asked.answer().report().droppedPassages()).isEqualTo(4);
        assertThat(asked.answer().snapshot().retrieval().relevance().enabled()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/passage-relevance'""",
                Integer.class, asked.answer().id())).isEqualTo(1);
    }

    @Test
    void neverFewerThanThreePassagesAreKept() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, null, "Where do quokkas live?");

        List<PassageView> passages = asked.of(AnswerEvent.Passages.class).get(0).passages();
        assertThat(passages).hasSizeGreaterThanOrEqualTo(3);
        assertThat(asked.answer().report().droppedPassages()).isEqualTo(8 - passages.size());
    }

    @Test
    void theFilterIsOffInTheOtherModesUnlessTheConversationTurnsItOn() {
        Asked off = ask(GroundingMode.LIBRARY_FIRST, null, "Where do quokkas hop near lighthouses and mudflats?");
        Asked on = ask(GroundingMode.LIBRARY_FIRST, true, "Where do quokkas hop near lighthouses and mudflats?");

        assertThat(off.of(AnswerEvent.Passages.class).get(0).passages()).hasSize(8);
        assertThat(off.answer().report().relevance().requested()).isFalse();
        assertThat(on.of(AnswerEvent.Passages.class).get(0).passages()).hasSize(4);
        assertThat(on.answer().report().droppedPassages()).isEqualTo(4);
    }

    @Test
    void whenNoPassageIsJudgedRelevantTheAnswerIsToldTheEvidenceIsWeak() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, null, "Which zebras graze beside volcanoes?");

        assertThat(asked.of(AnswerEvent.Passages.class).get(0).passages()).hasSize(3);
        assertThat(asked.answer().report().weakEvidence()).isTrue();
        assertThat(asked.done().report().weakEvidence()).isTrue();
        // the generation was told (the stub answers that the passages establish no answer), and nothing is cited
        assertThat(asked.done().content()).contains("evidence ends there");
        assertThat(asked.done().citations()).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT request->>'system' FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/answer'""",
                String.class, asked.answer().id())).contains("EVIDENCE WARNING");
    }

    @Test
    void passagesThatWereJudgedRelevantAreNotWeak() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, null, "Where can quokkas hop across mudflats near lighthouses?");

        assertThat(asked.answer().report().weakEvidence()).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT request->>'system' FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/answer'""",
                String.class, asked.answer().id())).doesNotContain("EVIDENCE WARNING");
    }

    @Test
    void strictModeCanRunWithoutTheFilter() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, false, "Where do quokkas hop near lighthouses and mudflats?");

        assertThat(asked.of(AnswerEvent.Passages.class).get(0).passages()).hasSize(8);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/passage-relevance'""",
                Integer.class, asked.answer().id())).isZero();
    }
}
