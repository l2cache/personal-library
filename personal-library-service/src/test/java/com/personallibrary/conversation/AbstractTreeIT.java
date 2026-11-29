package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Two books that both say something about quokkas (eight sections each: four relevant, four about gardens), and the
 * helpers the tree tests share.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractTreeIT extends AbstractIntegrationTest {

    static final String FIRST = "Where do quokkas hop across mudflats near lighthouses?";
    static final String SECOND = "and what about the second one?";
    static final String OTHER = "How tall are quokka lighthouses on mudflats?";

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
    UUID bookA;
    UUID bookB;

    @BeforeAll
    void seedTwoBooks() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        bookA = seedBook("Tree Book A ");
        bookB = seedBook("Tree Book B ");
    }

    /**
     * The uploaded files' own jobs would index the books again; a job engine that runs later in the same JVM (the
     * batch and classification tests do) would run them and use up what those tests arm at the stub vendor. Seeding
     * skips the pending ones; this also covers what was running or queued behind them, once the tests are through.
     */
    @AfterAll
    void leaveNoJobsBehind() {
        jdbc.update("UPDATE processing_job SET status = 'SKIPPED' WHERE book_id IN (?, ?) AND status IN "
                + "('PENDING', 'RUNNING', 'AWAITING_BATCH', 'BATCH_INCOMPLETE', 'BLOCKED')", bookA, bookB);
    }

    private UUID seedBook(String title) throws Exception {
        UUID book = fixture.library.upload(title + System.nanoTime(), List.of("Alice Author"), List.of());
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
        return book;
    }

    Conversation conversation(SourceScope scope, String retrievalJson) {
        return fixture.conversation(ConversationFixture.settings(scope, GroundingMode.LIBRARY_FIRST, null,
                retrievalJson, false));
    }

    Conversation conversation() {
        return conversation(new SourceScope.OneBook(bookA), "{\"neighbours\":0,\"limit\":3}");
    }

    MessageTree tree(UUID conversation) {
        return new MessageTree(conversations.detail(conversation).messages().stream().map(m -> m.message()).toList());
    }

    List<Map<String, Object>> passageRows(UUID answer) {
        return jdbc.queryForList("SELECT label, book_id, passage->>'text' AS text FROM message_passage"
                + " WHERE message_id = ? ORDER BY rank", answer);
    }

    int calls(UUID answer, String prompt) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE message_id = ? AND prompt_id = ?",
                Integer.class, answer, prompt);
    }
}
