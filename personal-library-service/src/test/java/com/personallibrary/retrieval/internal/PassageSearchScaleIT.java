package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.PassageScope;
import com.personallibrary.retrieval.SearchOptions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Measures the search at the real vector size: 60 books x 1,500 chunks x 1,024 dimensions, exact scan against the HNSW
 * path for scopes of 1, 10 and 45 books and the whole library. Opt-in (it takes minutes and a gigabyte of disk):
 * {@code PL_PERF=1 .\gradlew.bat test --tests "*PassageSearchScaleIT" -i}; the numbers are printed as {@code PERF1024}
 * and written down in {@code documentation/retrieval/passage-search.md}.
 */
@EnabledIfEnvironmentVariable(named = "PL_PERF", matches = ".+")
class PassageSearchScaleIT extends AbstractIntegrationTest {

    private static final int BOOKS = 60;
    private static final int CHUNKS = 1500;
    private static final int DIMENSIONS = 1024;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JdbcClient client;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void measure() {
        String key = "test/scale-" + System.nanoTime();
        long t0 = System.nanoTime();
        int spaceId = jdbc.queryForObject("""
                INSERT INTO embedding_space (key, vendor, model, dimensions, status)
                VALUES (?, 'test', ?, ?, 'INACTIVE') RETURNING id""", Integer.class, key, key, DIMENSIONS);
        List<UUID> books = new ArrayList<>();
        for (int b = 0; b < BOOKS; b++) {
            UUID book = com.personallibrary.retrieval.SeededPassages.book(jdbc);
            books.add(book);
            jdbc.update("""
                    INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                        char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                    SELECT gen_random_uuid(), ?, n, gen_random_uuid(), CASE WHEN n % 40 = 0 THEN 'BIBLIOGRAPHY'
                           ELSE 'CHAPTER' END, 'T', 'T', n * 1000, n * 1000, n * 1000 + 1000, 1, 1, 300,
                           'w' || (random() * 3000)::int || ' w' || (random() * 3000)::int || ' w'
                           || (random() * 3000)::int || ' alpha beta', gen_random_uuid()::text
                    FROM generate_series(0, ?) n""", book, CHUNKS - 1);
            jdbc.update("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    SELECT c.id, ?, c.book_id,
                           (SELECT array_agg(random()::real - 0.5) FROM generate_series(1, ?) g
                            WHERE c.id IS NOT NULL)::vector
                    FROM chunk c WHERE c.book_id = ?""", spaceId, DIMENSIONS, book);
            jdbc.update("""
                    INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count,
                                           token_count) VALUES (?, 1, now(), 'scale', ?, 0)""", book, CHUNKS);
            jdbc.update("""
                    INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                    VALUES (?, ?, ?, ?, now())""", book, spaceId, CHUNKS, CHUNKS);
        }
        System.out.printf("PERF1024 seeded %d chunks in %d s%n", BOOKS * CHUNKS, (System.nanoTime() - t0) / 1_000_000_000L);
        t0 = System.nanoTime();
        jdbc.execute("SET maintenance_work_mem = '1GB'");
        jdbc.execute("CREATE INDEX chunk_embedding_hnsw_" + spaceId + " ON chunk_embedding USING hnsw ((embedding::vector("
                + DIMENSIONS + ")) vector_cosine_ops) WHERE space_id = " + spaceId);
        System.out.printf("PERF1024 HNSW built in %d s%n", (System.nanoTime() - t0) / 1_000_000_000L);
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");

        JdbcPassageSearch exact = new JdbcPassageSearch(client, spaces, embeddings, transactions, PoolProperties.defaults(), Long.MAX_VALUE);
        JdbcPassageSearch approximate = new JdbcPassageSearch(client, spaces, embeddings, transactions, PoolProperties.defaults(), 0);
        float[] query = new float[DIMENSIONS];
        java.util.Random random = new java.util.Random(3);
        for (int i = 0; i < query.length; i++) {
            query[i] = random.nextFloat() - 0.5f;
        }
        SearchOptions options = SearchOptions.of(10).inSpace(key);
        record Scope(String name, PassageScope scope) {
        }
        List<Scope> scopes = List.of(new Scope("1 book", PassageScope.books(books.subList(0, 1))),
                new Scope("10 books", PassageScope.books(books.subList(0, 10))),
                new Scope("45 books", PassageScope.books(books.subList(0, 45))),
                new Scope("whole library", PassageScope.library()));
        for (Scope s : scopes) {
            time("exact       " + s.name(), () -> exact.vector(s.scope(), query, options));
            time("approximate " + s.name(), () -> approximate.vector(s.scope(), query, options));
        }
        time("full text, 2 common words, library", () -> exact.fullText(PassageScope.library(), "alpha beta", options));
    }

    /** First run (buffers as the index build and the previous query left them) and the median of 10 later runs. */
    private void time(String name, Supplier<List<Passage>> run) {
        long t = System.nanoTime();
        int rows = run.get().size();
        double first = (System.nanoTime() - t) / 1e6;
        List<Double> times = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            t = System.nanoTime();
            run.get();
            times.add((System.nanoTime() - t) / 1e6);
        }
        times.sort(Double::compare);
        System.out.printf("PERF1024 %-36s first %8.1f ms  warm median %8.1f ms  (%d rows)%n", name, first,
                times.get(5), rows);
    }
}
