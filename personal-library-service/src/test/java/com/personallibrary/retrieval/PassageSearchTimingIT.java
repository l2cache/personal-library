package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Timing of the passage search on a library of 300 books with 1,500 chunks each (450,000 chunks), in a 64-dimensional
 * space (the real spaces have 1024 or 1536 dimensions, so the index is smaller and faster here than in life; the
 * numbers show that scope, readiness and ranking cost no more than the index scan). The bounds are loose so that a slow
 * machine does not fail the build; the measured times are printed.
 */
@Tag("timing")
class PassageSearchTimingIT extends AbstractIntegrationTest {

    private static final int BOOKS = 300;
    private static final int CHUNKS = 1500;
    private static final int DIMENSIONS = 64;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PassageSearch search;

    @Test
    void searchesOverThreeHundredBooksAreFast() {
        String key = "test/timing-" + System.nanoTime();
        long started = System.nanoTime();
        int spaceId = seed(key);
        System.out.printf("PASSAGE-TIMING seeded %d chunks in %d s%n", BOOKS * CHUNKS,
                (System.nanoTime() - started) / 1_000_000_000L);

        List<UUID> books = jdbc.queryForList("SELECT book_id FROM chunk_set WHERE fingerprint = 'timing'", UUID.class);
        assertThat(books).hasSize(BOOKS);
        Random random = new Random(7);
        float[] query = new float[DIMENSIONS];
        for (int i = 0; i < query.length; i++) {
            query[i] = random.nextFloat() - 0.5f;
        }
        SearchOptions options = SearchOptions.of(10).inSpace(key);
        PassageScope tenBooks = PassageScope.books(books.subList(0, 10));
        PassageScope oneBook = PassageScope.books(books.subList(5, 6));

        // the unscoped vector search must be answered by the space's HNSW index
        String plan = String.join("\n", jdbc.queryForList("EXPLAIN SELECT ce.chunk_id FROM chunk_embedding ce "
                + "WHERE ce.space_id = " + spaceId + " ORDER BY (ce.embedding::vector(" + DIMENSIONS
                + ")) <=> '[" + "0,".repeat(DIMENSIONS - 1) + "1]'::vector(" + DIMENSIONS + ") LIMIT 10",
                String.class));
        assertThat(plan).contains("chunk_embedding_hnsw_" + spaceId);

        assertThat(search.vector(tenBooks, query, options)).hasSize(10);
        assertThat(search.vector(oneBook, query, options)).hasSize(10);
        assertThat(search.fullText(PassageScope.library(), "alpha beta gamma", options)).hasSize(10);
        report("vector, whole library", () -> search.vector(PassageScope.library(), query, options));
        report("vector, 10 books", () -> search.vector(tenBooks, query, options));
        report("vector, 1 book", () -> search.vector(oneBook, query, options));
        report("full text, whole library, rare word", () -> search.fullText(PassageScope.library(), "needle", options));
        report("full text, whole library, common words",
                () -> search.fullText(PassageScope.library(), "alpha beta gamma", options));
        double hybrid = report("hybrid, whole library",
                () -> search.hybrid(PassageScope.library(), "needle alpha", query, options));
        assertThat(hybrid).as("median hybrid search in ms").isLessThan(2000);
    }

    /** Median of 15 runs in ms after 3 warm-up runs. */
    private double report(String name, Supplier<List<Passage>> run) {
        for (int i = 0; i < 3; i++) {
            run.get();
        }
        List<Double> times = new ArrayList<>();
        int results = 0;
        for (int i = 0; i < 15; i++) {
            long t = System.nanoTime();
            results = run.get().size();
            times.add((System.nanoTime() - t) / 1e6);
        }
        times.sort(Double::compare);
        double median = times.get(times.size() / 2);
        System.out.printf("PASSAGE-TIMING %-42s median %7.1f ms  max %7.1f ms  (%d results)%n", name, median,
                times.get(times.size() - 1), results);
        return median;
    }

    private int seed(String key) {
        int spaceId = jdbc.queryForObject("""
                INSERT INTO embedding_space (key, vendor, model, dimensions, status)
                VALUES (?, 'test', ?, ?, 'INACTIVE') RETURNING id""", Integer.class, key, key, DIMENSIONS);
        for (int b = 0; b < BOOKS; b++) {
            UUID book = SeededPassages.book(jdbc);
            jdbc.update("""
                    INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                        char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                    SELECT gen_random_uuid(), ?, n, gen_random_uuid(), 'CHAPTER', 'T', 'T', n * 1000, n * 1000,
                           n * 1000 + 1000, 1, 1, 300,
                           'w' || (random() * 3000)::int || ' w' || (random() * 3000)::int || ' w'
                           || (random() * 3000)::int || ' w' || (random() * 3000)::int
                           || CASE WHEN n = 7 AND ? % 50 = 0 THEN ' needle' ELSE '' END
                           || CASE WHEN n % 3 = 0 THEN ' alpha beta' ELSE ' gamma' END,
                           gen_random_uuid()::text
                    FROM generate_series(0, ?) n""", book, b, CHUNKS - 1);
            jdbc.update("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    SELECT c.id, ?, c.book_id, (SELECT array_agg(random()::real - 0.5) FROM generate_series(1, ?) g WHERE c.id IS NOT NULL)::vector
                    FROM chunk c WHERE c.book_id = ?""", spaceId, DIMENSIONS, book);
            jdbc.update("""
                    INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count,
                                           token_count) VALUES (?, 1, now(), 'timing', ?, 0)""", book, CHUNKS);
            jdbc.update("""
                    INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                    VALUES (?, ?, ?, ?, now())""", book, spaceId, CHUNKS, CHUNKS);
        }
        long index = System.nanoTime();
        jdbc.execute("CREATE INDEX chunk_embedding_hnsw_" + spaceId + " ON chunk_embedding USING hnsw ((embedding::vector("
                + DIMENSIONS + ")) vector_cosine_ops) WHERE space_id = " + spaceId);
        System.out.printf("PASSAGE-TIMING HNSW index built in %d s%n", (System.nanoTime() - index) / 1_000_000_000L);
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");
        return spaceId;
    }
}
