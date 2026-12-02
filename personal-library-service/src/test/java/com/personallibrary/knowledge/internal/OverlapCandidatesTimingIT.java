package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Timing of the candidate search of OVERLAP: the search of one book at a time (the statement the stage used before, kept
 * in {@link OverlapCandidatesIT}) against the single pass, for 300 anchors, on a library of 240 books of 500 chunks
 * (120,000 chunks, the owner's library) and on one of 2,000 books of 60 chunks (the same number of chunks, many more
 * books). Random vectors at the real vector size. Run on demand:
 * {@code .\gradlew.bat timingTest --tests "*OverlapCandidatesTimingIT"}; the numbers are printed as
 * {@code OVERLAP-TIMING}. The old search of the 2,000-book library is measured on 100 of its books and multiplied.
 */
@Tag("timing")
@AutoConfigureMockMvc
class OverlapCandidatesTimingIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JdbcClient client;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    OverlapStage stage;
    @Autowired
    javax.sql.DataSource dataSource;

    @Test
    void theSinglePassIsFasterOnTheOwnersLibraryAndOnTwoThousandBooks() throws Exception {
        EmbeddingSpace space = spaces.active();
        jdbc.execute("DROP INDEX IF EXISTS chunk_embedding_hnsw_" + space.id());
        run("240 books x 500 chunks", space, 240, 500, 240);
        jdbc.update("DELETE FROM chunk");
        run("2000 books x 60 chunks", space, 2000, 60, 100);
    }

    private void run(String name, EmbeddingSpace space, int books, int chunks, int oldSample)
            throws Exception {
        long t0 = System.nanoTime();
        UUID self = seedBooks(space, 1, 500).get(0);
        List<UUID> others = seedBooks(space, books, chunks);
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");
        System.out.printf("OVERLAP-TIMING %s seeded in %d s%n", name, (System.nanoTime() - t0) / 1_000_000_000L);
        List<UUID> anchors = jdbc.queryForList("SELECT chunk_id FROM (SELECT chunk_id, row_number() OVER (ORDER BY"
                + " chunk_id) n FROM chunk_embedding WHERE book_id = ?) x WHERE n % 5 = 1 LIMIT 300", UUID.class, self);

        String d = Integer.toString(space.dimensions());
        String arr = "{" + others.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",")) + "}";
        String anchorArr = "{" + anchors.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",")) + "}";
        t0 = System.nanoTime();
        int found = 0;
        for (int from = 0; from < others.size(); from += OverlapStage.BOOKS_PER_SEARCH) {
            found += stage.matches(space, anchors, others.subList(from, Math.min(others.size(),
                    from + OverlapStage.BOOKS_PER_SEARCH))).size();
        }
        System.out.printf("OVERLAP-TIMING %s: single pass (the stage's statement, batches of %d books): %.1f s (%d"
                + " matches)%n", name, OverlapStage.BOOKS_PER_SEARCH, (System.nanoTime() - t0) / 1e9, found);
        // the same join without the casts to the vector size, for comparison
        String[][] variants = {{"no casts", "eb.embedding <=> ea.embedding"}};
        for (String[] variant : variants) {
            String sql = "SELECT count(*) FROM (SELECT ea.chunk_id AS anchor, eb.chunk_id, " + variant[1]
                    + " AS dist FROM chunk_embedding eb JOIN chunk cb ON cb.id = eb.chunk_id CROSS JOIN chunk_embedding ea"
                    + " WHERE eb.space_id = " + space.id() + " AND eb.book_id = ANY ('" + arr + "'::uuid[])"
                    + " AND cb.section_kind IN ('PART', 'CHAPTER', 'SECTION', 'APPENDIX') AND ea.space_id = " + space.id()
                    + " AND ea.chunk_id = ANY ('" + anchorArr + "'::uuid[])) y WHERE y.dist <= 0.25";
            t0 = System.nanoTime();
            Long n = jdbc.queryForObject(sql, Long.class);
            System.out.printf("OVERLAP-TIMING %s: single pass %s: %.1f s (%d matches)%n", name, variant[0],
                    (System.nanoTime() - t0) / 1e9, n);
        }
        t0 = System.nanoTime();
        int matches = 0;
        for (UUID other : others.subList(0, oldSample)) {
            matches += OverlapCandidatesIT.legacyMatches(client, space, anchors, other).size();
        }
        double old = (System.nanoTime() - t0) / 1e9;
        System.out.printf("OVERLAP-TIMING %s: one book at a time, %d books: %.1f s, all %d books: %.1f s (%d matches)%n",
                name, oldSample, old, books, old * books / oldSample, matches);
    }

    /**
     * {@code books} books of {@code chunks} chunks each: the chunk rows and random vectors only (what the search reads),
     * written in one connection that does not check the foreign keys, so that no book has to be uploaded.
     */
    private int seeded;

    private List<UUID> seedBooks(EmbeddingSpace space, int books, int chunks) throws Exception {
        List<UUID> ids = new ArrayList<>();
        for (int b = 0; b < books; b++) {
            ids.add(UUID.randomUUID());
        }
        try (java.sql.Connection c = dataSource.getConnection()) {
            c.createStatement().execute("SET session_replication_role = replica");
            try (java.sql.PreparedStatement chunksInsert = c.prepareStatement("""
                    INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                        char_start, core_start, char_end, page_start, page_end, label_start, label_end, token_count,
                        text, text_hash)
                    SELECT gen_random_uuid(), b, n, gen_random_uuid(), 'CHAPTER', 'Chapter', 'Chapter', n * 1000,
                           n * 1000, n * 1000 + 1000, 1, 1, '1', '1', 300, 'w', gen_random_uuid()::text
                    FROM unnest(?::uuid[]) b, generate_series(0, ?) n""")) {
                chunksInsert.setString(1, "{" + ids.stream().map(UUID::toString).collect(
                        java.util.stream.Collectors.joining(",")) + "}");
                chunksInsert.setInt(2, chunks - 1);
                chunksInsert.executeUpdate();
            }
            // a vector is the product of two of 1,000 random vectors (unique pair per chunk): unrelated, and cheap to make
            c.createStatement().execute("CREATE TABLE IF NOT EXISTS timing_pool AS SELECT i, (SELECT array_agg("
                    + "random()::real - 0.5) FROM generate_series(1, " + space.dimensions() + ") g WHERE i IS NOT NULL)"
                    + "::vector AS v FROM generate_series(0, 999) i");
            try (java.sql.PreparedStatement vectors = c.prepareStatement("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    SELECT k.id, ?, k.book_id, pa.v * pb.v
                    FROM (SELECT id, book_id, (row_number() OVER ())::int + ? AS g FROM chunk
                          WHERE book_id = ANY (?::uuid[])) k
                    JOIN timing_pool pa ON pa.i = k.g % 1000 JOIN timing_pool pb ON pb.i = (k.g / 1000) % 1000""")) {
                vectors.setInt(1, space.id());
                vectors.setInt(2, seeded);
                vectors.setString(3, "{" + ids.stream().map(UUID::toString).collect(
                        java.util.stream.Collectors.joining(",")) + "}");
                vectors.executeUpdate();
                seeded += ids.size() * chunks;
            }
        }
        return ids;
    }
}
