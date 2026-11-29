package com.personallibrary.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Timing of the whole retriever (scope resolution, query embedding, legs, diversification, neighbours, citation data) per
 * kind of scope on a seeded library: 60 books of 1,500 chunks (90,000 chunks) in the active embedding space at its real
 * vector size, 25 chapters of 2 sections each per book, with its HNSW index. The relevance decision is not part of it
 * (the stub answers it locally; a vendor round trip is added to it). Run on demand:
 * {@code .\gradlew.bat timingTest --tests "*ScopedSearchTimingIT"}; the numbers are printed as {@code SCOPE-TIMING}.
 */
@Tag("timing")
@AutoConfigureMockMvc
class ScopedSearchTimingIT extends AbstractIntegrationTest {

    private static final int BOOKS = 60;
    private static final int CHAPTERS = 25;
    private static final int PER_CHAPTER = 60;
    private static final int CHUNKS = CHAPTERS * PER_CHAPTER;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    ScopeResolver resolver;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void everyKindOfScopeIsFastOnANinetyThousandChunkLibrary() throws Exception {
        EmbeddingSpace space = spaces.active();
        LibraryFixture lib = new LibraryFixture(mvc, json);
        long t0 = System.nanoTime();
        jdbc.execute("DROP INDEX IF EXISTS chunk_embedding_hnsw_" + space.id());
        List<UUID> books = new ArrayList<>();
        for (int b = 0; b < BOOKS; b++) {
            UUID book = lib.upload("Timing book " + b + " " + System.nanoTime(), List.of("Timing Author " + (b % 7)),
                    List.of());
            books.add(book);
            seed(book, space);
            progress.setStatus(new BookId(book), IndexingStatus.READY);
            progress.setQuestionReadiness(new BookId(book), space.key(), java.time.Instant.now());
        }
        System.out.printf("SCOPE-TIMING seeded %d chunks (%d dimensions) in %d s%n", BOOKS * CHUNKS, space.dimensions(),
                (System.nanoTime() - t0) / 1_000_000_000L);
        t0 = System.nanoTime();
        jdbc.execute("SET maintenance_work_mem = '1GB'");
        jdbc.execute("CREATE INDEX chunk_embedding_hnsw_" + space.id() + " ON chunk_embedding USING hnsw ((embedding::vector("
                + space.dimensions() + ")) vector_cosine_ops) WHERE space_id = " + space.id());
        System.out.printf("SCOPE-TIMING HNSW built in %d s%n", (System.nanoTime() - t0) / 1_000_000_000L);
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");

        String manual = lib.post("/api/collections", "{\"name\":\"Timing " + System.nanoTime() + "\",\"kind\":\"MANUAL\"}", 201)
                .get("id").asText();
        for (UUID book : books.subList(0, 10)) {
            lib.put("/api/collections/" + manual + "/books/" + book, "{}", 200);
        }
        UUID someBook = books.get(3);
        UUID chapter = jdbc.queryForObject("SELECT id FROM section WHERE book_id = ? AND ordinal = 30", UUID.class, someBook);
        UUID section = jdbc.queryForObject("SELECT id FROM section WHERE book_id = ? AND ordinal = 31", UUID.class, someBook);

        RetrievalSettings defaults = RetrievalSettings.defaults();
        RetrievalSettings filtered = RetrievalSettings.fromJson("{\"relevance\":{\"enabled\":true}}");
        Map<String, SourceScope> scopes = new java.util.LinkedHashMap<>();
        scopes.put("section (1 section)", new SourceScope.OfSection(someBook, section, null));
        scopes.put("chapter (3 sections)", new SourceScope.OfSection(someBook, chapter, null));
        scopes.put("one book (1,500 chunks)", new SourceScope.OneBook(someBook));
        scopes.put("selected 10 books", new SourceScope.SelectedBooks(books.subList(0, 10)));
        scopes.put("collection of 10 books", new SourceScope.OfCollection(UUID.fromString(manual)));
        scopes.put("selected 45 books", new SourceScope.SelectedBooks(books.subList(0, 45)));
        scopes.put("entire library (60 books)", new SourceScope.Library());
        String question = "alpha beta how does the author explain the aggregate boundary";
        for (var entry : scopes.entrySet()) {
            time("resolve   " + entry.getKey(), () -> resolver.resolve(entry.getValue()).bookCount());
            time("retrieve  " + entry.getKey(), () -> retriever.retrieve(new PassageRetriever.Request(question,
                    entry.getValue(), defaults)).passages().size());
        }
        time("retrieve  entire library + relevance (stub decision)", () -> retriever.retrieve(
                new PassageRetriever.Request(question, new SourceScope.Library(), filtered)).passages().size());
        // where the time of a few-books scope goes: each leg alone, the exact scan against the HNSW path
        float[] vector = embeddings.embed(com.personallibrary.model.EmbeddingGateway.Call.of(List.of(question),
                com.personallibrary.model.EmbeddingGateway.Purpose.QUERY,
                com.personallibrary.model.CallContext.of("timing"))).vectors().get(0);
        var options = com.personallibrary.retrieval.SearchOptions.of(60).inSpace(space.key());
        var exact = new com.personallibrary.retrieval.internal.JdbcPassageSearchFactory(jdbcClient, spaces, embeddings,
                transactions, Long.MAX_VALUE).create();
        var approximate = new com.personallibrary.retrieval.internal.JdbcPassageSearchFactory(jdbcClient, spaces,
                embeddings, transactions, 0).create();
        for (int n : new int[] {1, 2, 5, 10, 20, 45}) {
            PassageScope scope = PassageScope.books(books.subList(0, n));
            time("leg vector exact       " + n + " books", () -> exact.vector(scope, vector, options).size());
            time("leg vector approximate " + n + " books", () -> approximate.vector(scope, vector, options).size());
            time("leg full text          " + n + " books", () -> exact.fullText(scope, question, options).size());
        }
        RetrievalResult sample = retriever.retrieve(new PassageRetriever.Request(question, new SourceScope.Library(), defaults));
        System.out.printf("SCOPE-TIMING breakdown, entire library: %s%n", sample.stats());
    }

    private void seed(UUID book, EmbeddingSpace space) {
        // sections: 25 chapters, each with its own text (20 chunks) and two sections of 20 chunks
        jdbc.update("""
                INSERT INTO book_text (book_id, generation, extractor_version, page_count, char_count, text_pages,
                                       failed_pages, has_text_layer)
                VALUES (?, 1, 'test', 10, ?, 10, 0, true)""", book, CHUNKS * 1000L);
        jdbc.update("INSERT INTO section_tree (book_id, text_generation, extractor_version, source) VALUES (?, 1, 'test', 'TOC')",
                book);
        jdbc.update("""
                INSERT INTO section (id, book_id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label,
                    pdf_page_start, pdf_page_end, char_start, char_end, source, page_basis, start_basis)
                SELECT gen_random_uuid(), ?, NULL, c * 3, 1, 'CHAPTER', 'HEURISTIC', 'Chapter ' || c, (1 + c * 20)::text,
                       1 + c * 20, 1 + c * 20 + 19, c * 60000, (c + 1) * 60000, 'TOC', 'LABEL', 'HEADING'
                FROM generate_series(0, ?) c""", book, CHAPTERS - 1);
        for (int part = 1; part <= 2; part++) {
            jdbc.update("""
                    INSERT INTO section (id, book_id, parent_id, ordinal, level, kind, kind_basis, title,
                        printed_page_label, pdf_page_start, pdf_page_end, char_start, char_end, source, page_basis,
                        start_basis)
                    SELECT gen_random_uuid(), ?, p.id, c * 3 + ?, 2, 'SECTION', 'HEURISTIC',
                           'Section ' || c || '.' || ?, NULL, 1 + c * 20 + ? * 6, 1 + c * 20 + ? * 6 + 6,
                           c * 60000 + ? * 20000, c * 60000 + ? * 20000 + 20000, 'TOC', 'LABEL', 'HEADING'
                    FROM generate_series(0, ?) c JOIN section p ON p.book_id = ? AND p.ordinal = c * 3""",
                    book, part, part, part, part, part, part, CHAPTERS - 1, book);
        }
        jdbc.update("""
                INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                    char_start, core_start, char_end, page_start, page_end, label_start, label_end, token_count, text,
                    text_hash)
                SELECT gen_random_uuid(), ?, n, s.id, s.kind, s.title, s.title, n * 1000, n * 1000, n * 1000 + 1000,
                       1 + n / 3, 1 + n / 3, (1 + n / 3)::text, (1 + n / 3)::text, 300,
                       'w' || (random() * 3000)::int || ' w' || (random() * 3000)::int || ' w' || (random() * 3000)::int
                       || ' alpha beta aggregate boundary author', gen_random_uuid()::text
                FROM generate_series(0, ?) n
                JOIN section s ON s.book_id = ? AND s.ordinal = (n / ?) * 3 + (n % ?) / 20""", book, CHUNKS - 1, book,
                PER_CHAPTER, PER_CHAPTER);
        jdbc.update("""
                INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                SELECT c.id, ?, c.book_id,
                       (SELECT array_agg(random()::real - 0.5) FROM generate_series(1, ?) g
                        WHERE c.id IS NOT NULL)::vector
                FROM chunk c WHERE c.book_id = ?""", space.id(), space.dimensions(), book);
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                VALUES (?, 1, now(), 'scope-timing', ?, 0)""", book, CHUNKS);
        jdbc.update("""
                INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                VALUES (?, ?, ?, ?, now())""", book, space.id(), CHUNKS, CHUNKS);
    }

    /** First run and the median of 15 later runs, in milliseconds. */
    private void time(String name, Supplier<Object> run) {
        long t = System.nanoTime();
        Object result = run.get();
        double first = (System.nanoTime() - t) / 1e6;
        List<Double> times = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            t = System.nanoTime();
            run.get();
            times.add((System.nanoTime() - t) / 1e6);
        }
        times.sort(Double::compare);
        System.out.printf("SCOPE-TIMING %-52s first %8.1f ms  median %8.1f ms  p max %8.1f ms  (%s)%n", name, first,
                times.get(7), times.get(14), result);
    }
}
