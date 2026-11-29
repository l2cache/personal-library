package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Two books for the intent tests: "Builders" with three chapters (each with its own text), and "Gartenbuch", a German
 * book. A chapter can be given a stored summary that rests on named chunks, as the SUMMARIZE stage writes it.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractIntentIT extends AbstractIntegrationTest {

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
    UUID builders;
    RetrievalLibrary.Seeded buildersSeeded;
    UUID garden;
    RetrievalLibrary.Seeded gardenSeeded;

    @BeforeAll
    void seedBooks() throws Exception {
        String u = String.valueOf(System.nanoTime());
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        builders = fixture.library.upload("Builders " + u, List.of("Alice Author"), List.of());
        garden = fixture.library.upload("Gartenbuch " + u, List.of("Bob Schreiber"), List.of());
        buildersSeeded = fixture.seeder.seed(builders, 1, false, true, List.of(
                sec("Chapter 1 Roots", Kind.CHAPTER, -1,
                        "The aggregate root guards the consistency boundary of the aggregate. Outside objects hold"
                                + " references only to the root.",
                        "Invariants are enforced inside the root before any change is saved."),
                sec("Chapter 2 Repositories", Kind.CHAPTER, -1,
                        "A repository loads and stores whole aggregates, one root at a time.",
                        "Queries return roots, never the objects inside an aggregate."),
                sec("Chapter 3 Factories", Kind.CHAPTER, -1,
                        "A factory builds a complete aggregate so that its invariants hold from the first moment.")));
        gardenSeeded = fixture.seeder.seed(garden, 1, false, false, List.of(
                sec("Der Sommergarten", Kind.CHAPTER, -1,
                        "Tomaten brauchen im Sommer viel Sonne und regelmäßig Wasser am Morgen.",
                        "Das Fensterbrett ist ein guter Platz für junge Kräuter vor dem ersten Frost.")));
    }

    SourceScope chapter(int index) {
        return new SourceScope.OfSection(builders, buildersSeeded.sectionIds().get(index), null);
    }

    ConversationSettings settings(SourceScope scope) {
        return ConversationFixture.settings(scope, GroundingMode.STRICT_LIBRARY);
    }

    Conversation conversation(SourceScope scope) {
        return fixture.conversation(settings(scope));
    }

    /** The chunks of the n-th section of the Builders book. */
    List<UUID> chunksOf(int section) {
        List<UUID> chunks = new ArrayList<>();
        for (int i = 0; i < buildersSeeded.chunkIds().size(); i++) {
            if (buildersSeeded.chunkSections().get(i) == section) {
                chunks.add(buildersSeeded.chunkIds().get(i));
            }
        }
        return chunks;
    }

    /** Stores the summary of a chapter as the SUMMARIZE stage would, resting on {@code supports}. */
    void summarise(int section, String text, List<UUID> supports) {
        long[] range = buildersSeeded.sectionRanges().get(section);
        jdbc.update("""
                INSERT INTO section_summary (id, book_id, level, top, section_id, ordinal, title, heading_path, char_start,
                                             char_end, text_generation, summary, supporting_chunk_ids, input_hash)
                VALUES (?, ?, 'LEAF', true, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS uuid[]), 'test')""",
                com.personallibrary.shared.UuidV7.generate(), builders, buildersSeeded.sectionIds().get(section), section,
                "Chapter " + (section + 1), "Chapter " + (section + 1), range[0], range[1], buildersSeeded.generation(),
                text, "{" + String.join(",", supports.stream().map(UUID::toString).toList()) + "}");
    }

    /** Records that the SUMMARIZE stage could not summarise a chapter, as it does after its attempts. */
    void gap(int section) {
        long[] range = buildersSeeded.sectionRanges().get(section);
        jdbc.update("""
                INSERT INTO summary_gap (book_id, section_id, level, title, heading_path, char_start, char_end,
                                         text_generation, input_hash, attempts, reason)
                VALUES (?, ?, 'LEAF', ?, ?, ?, ?, ?, 'test', 0, 'The model returned no usable summary')""",
                builders, buildersSeeded.sectionIds().get(section), "Chapter " + (section + 1),
                "Chapter " + (section + 1), range[0], range[1], buildersSeeded.generation());
    }

    Asked ask(UUID conversation, String question, Intent intent, IntentInputs inputs, boolean auto) {
        List<AnswerEvent> events = new ArrayList<>();
        Message answer = answers.ask(new AnswerService.Ask(conversation, null, false, question, intent, null, inputs,
                auto), events::add);
        return new Asked(answer, events);
    }
}
