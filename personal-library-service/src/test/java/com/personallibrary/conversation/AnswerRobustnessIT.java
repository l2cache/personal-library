package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * What an answer does when something around it goes wrong or is too big: a claim check that covers only part of a long
 * answer, a repair pass or a second check that fails, a chunk that is replaced while the answer is being made, and
 * sentences that name no source in the modes that do not check claims.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnswerRobustnessIT extends AbstractIntegrationTest {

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

    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        book = fixture.library.upload("Robust Book " + System.nanoTime(), List.of("Alice Author"), List.of());
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
    }

    private Asked ask(GroundingMode mode, String suffix) {
        // the relevance filter is off: these tests are about what happens to the answer, not to the passages
        return fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book), mode, null,
                null, false)).id(), QUESTION + " " + suffix);
    }

    @Test
    void sentencesBeyondTheLimitOfTheClaimCheckAreReportedNotCountedAsChecked() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, "MANY");

        AnswerReport.Support support = asked.answer().report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.PARTIAL);
        assertThat(support.checkedSentences()).isEqualTo(120);
        assertThat(support.unchecked()).isEqualTo(11);
        assertThat(support.reason()).contains("beyond the limit of 120");
        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
    }

    @Test
    void aRepairPassThatFailsKeepsTheFirstAnswerWithItsFlags() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, "UNSUPPORTED REPAIRFAIL");

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().content()).contains("UNSUPPORTED");
        assertThat(asked.answer().unsupportedClaims()).hasSize(1);
        assertThat(asked.answer().unsupportedClaims().get(0).reason()).isEqualTo("UNSUPPORTED");
        AnswerReport.Support support = asked.answer().report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.UNAVAILABLE);
        assertThat(support.repaired()).isFalse();
        assertThat(support.flaggedFirst()).isEqualTo(1);
        assertThat(support.reason()).contains("repair pass could not be made", "MODEL_REQUEST_REJECTED");
        assertThat(asked.done().content()).isEqualTo(asked.answer().content());
    }

    @Test
    void aSecondCheckThatFailsKeepsTheFirstAnswerWithItsFlags() {
        Asked asked = ask(GroundingMode.STRICT_LIBRARY, "UNSUPPORTED RECHECKFAIL");

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().content()).contains("UNSUPPORTED").doesNotContain("RECHECKFAIL");
        assertThat(asked.answer().unsupportedClaims()).hasSize(1);
        AnswerReport.Support support = asked.answer().report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.UNAVAILABLE);
        assertThat(support.repaired()).isFalse();
        assertThat(support.reason()).contains("repaired answer could not be checked");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE message_id = ? AND prompt_id = 'answer/repair'""", Integer.class,
                asked.answer().id())).isEqualTo(1);
    }

    @Test
    void aChunkThatIsReplacedWhileTheAnswerIsMadeDoesNotFailTheCitation() {
        Asked asked = ask(GroundingMode.LIBRARY_FIRST, "");
        Citation made = asked.done().citations().get(0);
        Citation orphan = new Citation(UUID.randomUUID(), asked.answer().id(), 99, made.label(), 0, UUID.randomUUID(),
                made.bookId(), null, made.title(), made.authors(), null, null, null, null, null, null, 1, 1, null, null,
                null, "claim", null, List.of(), null, null, Instant.now(), null);

        store.insertCitations(List.of(orphan));

        // the chunk it names does not exist (any more): the citation is stored without the pointer
        assertThat(store.findCitation(orphan.id()).orElseThrow().chunkId()).isNull();
        assertThat(store.findCitation(made.id()).orElseThrow().chunkId()).isEqualTo(made.chunkId());
    }

    @Test
    void sentencesThatNameNoSourceAreReportedInTheModesThatDoNotCheckClaims() {
        for (GroundingMode mode : List.of(GroundingMode.LIBRARY_FIRST, GroundingMode.GENERAL)) {
            Asked asked = ask(mode, "UNMARKED");

            List<AnswerReport.UnsourcedSentence> unsourced = asked.answer().report().unsourced();
            assertThat(unsourced).as(mode.name()).hasSize(1);
            AnswerReport.UnsourcedSentence sentence = unsourced.get(0);
            assertThat(sentence.text()).isEqualTo("A plain statement about the subject matter that names no source at all.");
            // the offsets point at the sentence in the stored text
            assertThat(asked.answer().content().substring(sentence.start(), sentence.end())).isEqualTo(sentence.text());
            assertThat(asked.done().report().unsourced()).isEqualTo(unsourced);
            assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        }
    }

    @Test
    void nothingIsReportedAsUnsourcedWhenEverySentenceNamesItsSourceOrIsGeneralKnowledge() {
        for (GroundingMode mode : List.of(GroundingMode.LIBRARY_FIRST, GroundingMode.GENERAL)) {
            Asked asked = ask(mode, "");

            assertThat(asked.answer().report().unsourced()).as(mode.name()).isEmpty();
        }
        // a strict answer has the claim check instead
        assertThat(ask(GroundingMode.STRICT_LIBRARY, "UNMARKED").answer().report().unsourced()).isEmpty();
    }
}
