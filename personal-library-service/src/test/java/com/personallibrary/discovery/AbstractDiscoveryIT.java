package com.personallibrary.discovery;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.LibraryReset;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.RetrievalLibrary.Sec;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Books and a knowledge graph for the discovery tests, written as the knowledge stages would have written them (the
 * stages themselves are tested elsewhere): seeded chunks, concepts with mentions and relations, and the readiness of the
 * books for discovery. A test builds the library it needs; the library is empty at the start of each test.
 */
@AutoConfigureMockMvc
abstract class AbstractDiscoveryIT extends AbstractIntegrationTest {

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

    LibraryFixture library;
    RetrievalLibrary seeder;

    @BeforeEach
    void emptyLibrary() {
        LibraryReset.empty(jdbc);
        jdbc.update("DELETE FROM discovery_run");
        library = new LibraryFixture(mvc, json);
        seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
    }

    /** A seeded book: its id and what was seeded. */
    record Book(UUID id, RetrievalLibrary.Seeded seeded) {
    }

    /** Uploads and seeds a book (ready for questions) with its sections of one chunk each, not yet ready for discovery. */
    Book book(String title, String author, String... chapters) throws Exception {
        return bookBy(title, List.of(author), chapters);
    }

    /** As {@link #book} for a book of several authors. */
    Book bookBy(String title, List<String> authors, String... chapters) throws Exception {
        UUID id = library.upload(title + " " + System.nanoTime(), authors, List.of());
        List<Sec> secs = new java.util.ArrayList<>();
        for (int i = 0; i < chapters.length; i++) {
            secs.add(sec("Chapter " + (i + 1) + " " + title, Kind.CHAPTER, -1, chapters[i]));
        }
        return new Book(id, seeder.seed(id, 1, false, true, secs));
    }

    /** A seeded book that is ready for discovery, read completely. */
    Book readyBook(String title, String author, String... chapters) throws Exception {
        Book book = book(title, author, chapters);
        ready(book, 0, 0, 10);
        return book;
    }

    /** A seeded book of several authors that is ready for discovery. */
    Book readyBookBy(String title, List<String> authors, String... chapters) throws Exception {
        Book book = bookBy(title, authors, chapters);
        ready(book, 0, 0, 10);
        return book;
    }

    /** Marks the book ready for discovery on its current text, with the gaps and skipped parts of its extraction. */
    void ready(Book book, int gaps, int skipped, int parts) {
        jdbc.update("""
                INSERT INTO book_discovery_readiness (book_id, space_key, text_generation, ready_at, gaps, skipped, parts)
                VALUES (?, ?, ?, now(), ?, ?, ?)
                ON CONFLICT (book_id) DO UPDATE SET gaps = EXCLUDED.gaps, skipped = EXCLUDED.skipped, parts = EXCLUDED.parts""",
                book.id(), spaces.active().key(), book.seeded().generation(), gaps, skipped, parts);
        jdbc.update("UPDATE book_card SET discovery_ready_at = now() WHERE book_id = ?", book.id());
    }

    void readingStatus(Book book, String status) throws Exception {
        library.put("/api/books/" + book.id() + "/reading-state", "{\"readingStatus\": \"" + status + "\"}", 200);
    }

    UUID concept(String name, String... aliases) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO concept (id, name, normalized_name, description) VALUES (?, ?, ?, ?)", id, name,
                name.toLowerCase(), "About " + name);
        for (String alias : aliases) {
            jdbc.update("INSERT INTO concept_alias (concept_id, alias, normalized_alias) VALUES (?, ?, ?)", id, alias,
                    alias.toLowerCase());
        }
        return id;
    }

    /** The book speaks of the concept in its chunk number {@code chunk} (0-based, one chunk per chapter). */
    void mention(UUID concept, Book book, int chunk, String kind, String statement) {
        UUID chunkId = book.seeded().chunkIds().get(chunk);
        var row = jdbc.queryForMap("SELECT core_start, char_end, page_start FROM chunk WHERE id = ?", chunkId);
        jdbc.update("""
                INSERT INTO concept_mention (id, concept_id, book_id, chunk_id, section_id, kind, statement, text_generation,
                    char_start, char_end, pdf_page)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), concept, book.id(), chunkId,
                book.seeded().sectionIds().get(book.seeded().chunkSections().get(chunk)), kind, statement,
                book.seeded().generation(), row.get("core_start"), row.get("char_end"), row.get("page_start"));
    }

    /** {@code from} must be understood before {@code to}, as the book's chunk number {@code chunk} says. */
    void prerequisite(UUID from, UUID to, Book book, int chunk) {
        jdbc.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id)
                VALUES (?, ?, ?, 'PREREQUISITE_OF', ?, ?)""", UUID.randomUUID(), from, to, book.id(),
                book.seeded().chunkIds().get(chunk));
    }

    /** Two books overlap by the score (the pair is stored with the smaller id first). */
    void overlap(Book a, Book b, double score) {
        boolean ordered = a.id().compareTo(b.id()) < 0;
        jdbc.update("""
                INSERT INTO book_overlap (book_a, book_b, space_id, score, shared_ratio_a, shared_ratio_b, section_pairs,
                    generation_a, generation_b) VALUES (?, ?, ?, ?, ?, ?, 1, 1, 1)""", ordered ? a.id() : b.id(),
                ordered ? b.id() : a.id(), spaces.active().id(), score, score, score);
    }

    /**
     * Two books overlap by the score in one pair of sections: chunk {@code chunkA} of book a with chunk {@code chunkB} of
     * book b (one chunk per chapter), the pair confirmed as {@code overlapping} under the topic label; the chunks are the
     * sample of the pair. The rows are stored as the OVERLAP stage stores them (the smaller id first, the books' real
     * text generations).
     */
    void sectionOverlap(Book a, Book b, double score, int chunkA, int chunkB, String topic, UUID topicConcept) {
        boolean ordered = a.id().compareTo(b.id()) < 0;
        Book low = ordered ? a : b;
        Book high = ordered ? b : a;
        int chunkLow = ordered ? chunkA : chunkB;
        int chunkHigh = ordered ? chunkB : chunkA;
        jdbc.update("""
                INSERT INTO book_overlap (book_a, book_b, space_id, score, shared_ratio_a, shared_ratio_b, section_pairs,
                    generation_a, generation_b) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)""", low.id(), high.id(),
                spaces.active().id(), score, score, score / 2, low.seeded().generation(), high.seeded().generation());
        var rowLow = jdbc.queryForMap("SELECT core_start, char_end, page_start, section_title, heading_path FROM chunk WHERE id = ?",
                low.seeded().chunkIds().get(chunkLow));
        var rowHigh = jdbc.queryForMap("SELECT core_start, char_end, page_start, section_title, heading_path FROM chunk WHERE id = ?",
                high.seeded().chunkIds().get(chunkHigh));
        String samples = "[{\"chunkA\": \"" + low.seeded().chunkIds().get(chunkLow) + "\", \"chunkB\": \""
                + high.seeded().chunkIds().get(chunkHigh) + "\", \"pageA\": 1, \"pageB\": 1, \"similarity\": 0.91}]";
        jdbc.update("""
                INSERT INTO section_overlap (id, book_a, book_b, section_a, section_b, title_a, title_b, heading_path_a,
                    heading_path_b, char_start_a, char_end_a, char_start_b, char_end_b, pdf_page_a, pdf_page_b, level, score,
                    similarity, topic_label, topic_concept_id, sample_pairs)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'overlapping', 0.8, 0.9, ?, ?, CAST(? AS jsonb))""",
                UUID.randomUUID(), low.id(), high.id(),
                low.seeded().sectionIds().get(low.seeded().chunkSections().get(chunkLow)),
                high.seeded().sectionIds().get(high.seeded().chunkSections().get(chunkHigh)),
                rowLow.get("section_title"), rowHigh.get("section_title"), rowLow.get("heading_path"),
                rowHigh.get("heading_path"), rowLow.get("core_start"), rowLow.get("char_end"), rowHigh.get("core_start"),
                rowHigh.get("char_end"), rowLow.get("page_start"), rowHigh.get("page_start"), topic, topicConcept, samples);
    }

    /** A category the books are in (the catalog card carries the ids, as the catalog projector writes them). */
    UUID category(String name, Book... books) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO category (id, name) VALUES (?, ?)", id, name + " " + id);
        for (Book book : books) {
            jdbc.update("INSERT INTO book_category (book_id, category_id, source) VALUES (?, ?, 'USER')", book.id(), id);
            jdbc.update("UPDATE book_card SET category_ids = category_ids || ?::uuid WHERE book_id = ?", id.toString(), book.id());
        }
        return id;
    }

    JsonNode getJson(String url, int expectedStatus) throws Exception {
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)).andReturn()
                .getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getStatus()).as(response.getContentAsString())
                .isEqualTo(expectedStatus);
        return json.readTree(response.getContentAsString());
    }

    // ----------------------------------------------------------------------------------------------------- the API

    JsonNode postJson(String url, String body) throws Exception {
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString());
    }

    int postStatus(String url, String body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse()
                .getStatus();
    }

    JsonNode getJson(String url) throws Exception {
        return json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)).andReturn().getResponse().getContentAsString());
    }

    static List<String> codes(JsonNode run) {
        List<String> codes = new java.util.ArrayList<>();
        run.path("notes").forEach(n -> codes.add(n.path("code").asString()));
        return codes;
    }
}
