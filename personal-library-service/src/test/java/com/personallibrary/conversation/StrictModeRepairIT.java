package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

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
 * The strict-mode claim check and its single repair pass. The stub decider flags a sentence that contains UNSUPPORTED;
 * the stub repair removes flagged sentences except those that contain KEEPME.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StrictModeRepairIT extends AbstractIntegrationTest {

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
        book = fixture.library.upload("Repair Design " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.",
                "A repository loads and stores whole aggregates, one root at a time.")));
    }

    private Asked ask(String question, GroundingMode mode) {
        // the relevance filter is off: these tests are about the claim check, not about which passages are kept
        return fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book), mode, null,
                null, false)).id(), question);
    }

    private List<Map<String, Object>> calls(UUID answer, String promptId) {
        return jdbc.queryForList("""
                SELECT id, mode, parent_call_id, purpose FROM llm_call WHERE message_id = ? AND prompt_id = ?
                ORDER BY started_at""", answer, promptId);
    }

    @Test
    void anAnswerThatPassesTheCheckIsNotRepaired() {
        Asked asked = ask(QUESTION, GroundingMode.STRICT_LIBRARY);

        assertThat(asked.answer().unsupportedClaims()).isEmpty();
        assertThat(asked.answer().report().support().status()).isEqualTo(AnswerReport.SupportStatus.CHECKED);
        assertThat(asked.answer().report().support().repaired()).isFalse();
        assertThat(asked.answer().report().support().checkedSentences()).isPositive();
        assertThat(calls(asked.answer().id(), "answer/repair")).isEmpty();
        assertThat(calls(asked.answer().id(), "answer/claim-support")).hasSize(1);
    }

    @Test
    void remarksAboutTheQuestionAndTheEvidenceAreNotFlaggedAndCostNoRepair() {
        Asked plain = ask(QUESTION, GroundingMode.STRICT_LIBRARY);
        Asked asked = ask(QUESTION + " META", GroundingMode.STRICT_LIBRARY);

        assertThat(asked.done().content()).contains("reading your question").contains("don\u2019t say whether");
        assertThat(asked.answer().unsupportedClaims()).isEmpty();
        AnswerReport.Support support = asked.answer().report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.CHECKED);
        assertThat(support.repaired()).isFalse();
        assertThat(support.flaggedFirst()).isZero();
        assertThat(calls(asked.answer().id(), "answer/repair")).isEmpty();
        assertThat(calls(asked.answer().id(), "answer/claim-support")).hasSize(1);
        // the two remarks were not even put to the decision
        assertThat(support.checkedSentences()).isEqualTo(plain.answer().report().support().checkedSentences());
    }

    @Test
    void aFlaggedSentenceIsRepairedOnceAndTheRepairIsLinkedToTheAnswerCall() {
        Asked asked = ask(QUESTION + " UNSUPPORTED", GroundingMode.STRICT_LIBRARY);

        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase)
                .containsExactly("RETRIEVING", "GENERATING", "CHECKING", "REPAIRING", "CHECKING");
        assertThat(asked.streamed()).contains("UNSUPPORTED");
        assertThat(asked.done().content()).doesNotContain("UNSUPPORTED");
        assertThat(asked.answer().unsupportedClaims()).isEmpty();
        AnswerReport.Support support = asked.answer().report().support();
        assertThat(support.repaired()).isTrue();
        assertThat(support.flaggedFirst()).isEqualTo(1);

        UUID generation = (UUID) calls(asked.answer().id(), "answer/answer").get(0).get("id");
        List<Map<String, Object>> repairs = calls(asked.answer().id(), "answer/repair");
        assertThat(repairs).hasSize(1);
        assertThat(repairs.get(0).get("parent_call_id")).isEqualTo(generation);
        assertThat(repairs.get(0).get("mode")).isEqualTo("ONLINE");
        List<Map<String, Object>> checks = calls(asked.answer().id(), "answer/claim-support");
        assertThat(checks).hasSize(2);
        assertThat(checks.get(0).get("parent_call_id")).isEqualTo(generation);
        assertThat(checks.get(1).get("parent_call_id")).isEqualTo(repairs.get(0).get("id"));
        // the citations are those of the repaired text
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.done().citations()).extracting(Citation::claim).noneMatch(c -> c.contains("UNSUPPORTED"));
    }

    @Test
    void aSentenceWithoutACitationIsFlaggedAndRemoved() {
        Asked asked = ask(QUESTION + " UNCITED", GroundingMode.STRICT_LIBRARY);

        assertThat(asked.streamed()).contains("An uncited statement");
        assertThat(asked.done().content()).doesNotContain("An uncited statement");
        assertThat(asked.answer().report().support().flaggedFirst()).isEqualTo(1);
        assertThat(asked.answer().unsupportedClaims()).isEmpty();
    }

    @Test
    void flagsThatSurviveTheRepairAreStoredAndShown() {
        Asked asked = ask(QUESTION + " KEEPME", GroundingMode.STRICT_LIBRARY);

        assertThat(asked.answer().unsupportedClaims()).hasSize(1);
        UnsupportedClaim claim = asked.answer().unsupportedClaims().get(0);
        assertThat(claim.reason()).isEqualTo("UNSUPPORTED");
        assertThat(claim.sentence()).contains("UNSUPPORTED", "KEEPME");
        assertThat(claim.labels()).containsExactly("P1");
        assertThat(claim.probability()).isNotNull().isLessThan(0.5);
        assertThat(asked.done().unsupportedClaims()).isEqualTo(asked.answer().unsupportedClaims());
        assertThat(asked.answer().report().support().repaired()).isTrue();
        // only one repair pass, however many flags remain
        assertThat(calls(asked.answer().id(), "answer/repair")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT jsonb_array_length(unsupported_claims) FROM message WHERE id = ?",
                Integer.class, asked.answer().id())).isEqualTo(1);
    }

    @Test
    void theOtherModesAreNeitherCheckedNorRepaired() {
        for (GroundingMode mode : List.of(GroundingMode.LIBRARY_FIRST, GroundingMode.GENERAL)) {
            Asked asked = ask(QUESTION + " UNSUPPORTED", mode);

            assertThat(asked.done().content()).contains("UNSUPPORTED");
            assertThat(asked.answer().unsupportedClaims()).isEmpty();
            assertThat(calls(asked.answer().id(), "answer/claim-support")).isEmpty();
            assertThat(calls(asked.answer().id(), "answer/repair")).isEmpty();
        }
    }

    @Test
    void anUnknownLabelIsDroppedFromTheAnswerAndReportedAndAGroupBecomesTwoCitations() {
        Asked asked = ask(QUESTION + " MARKERS", GroundingMode.LIBRARY_FIRST);

        assertThat(asked.done().content()).doesNotContain("P99");
        assertThat(asked.answer().report().unknownLabels()).containsExactly("P99");
        assertThat(asked.done().citations()).extracting(Citation::ordinal)
                .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, asked.done().citations().size())
                        .boxed().toList());
        assertThat(asked.done().citations()).extracting(Citation::label).startsWith("P1");
    }
}
