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
        UUID id = library.upload(title + " " + System.nanoTime(), List.of(author), List.of());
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
