package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Timing of the candidate search of OVERLAP through the chunk index against the exact single pass, for 300 anchors
 * on libraries of 260 books of 460 chunks (120,000 chunks, the owner's library) and of 2,000 books of 200 chunks
 * (400,000 chunks). Clustered random vectors at the real vector size (the test measures the speed of the searches, not the matches), sections of three chunks (the same section id for each three of the chunks). Run on demand:
 * {@code .\gradlew.bat timingTest --tests "*OverlapIndexTimingIT"}; the numbers are printed as {@code OVERLAP-INDEX-TIMING}.
 * The exact pass is measured once per library; the search through the index on five books.
 */
@Tag("timing")
@AutoConfigureMockMvc
class OverlapIndexTimingIT extends AbstractIntegrationTest {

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
    BookIndex index;
    @Autowired
    javax.sql.DataSource dataSource;

    @Test
    void theSearchThroughTheChunkIndexScalesBetterThanTheExactPass() throws Exception {
        EmbeddingSpace space = spaces.active();
        run("260 books x 460 chunks", space, 260, 460);
        jdbc.update("DELETE FROM chunk");
        run("2000 books x 200 chunks", space, 2000, 200);
    }

    private void run(String name, EmbeddingSpace space, int books, int chunks) throws Exception {
        // the index is built after the vectors are there (the build is much faster than the inserts)
        jdbc.execute("DROP INDEX IF EXISTS chunk_embedding_hnsw_" + space.id());
        UUID self = seedBooks(space, 1, 500).get(0);
        List<UUID> others = seedBooks(space, books, chunks);
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");
        long t0 = System.nanoTime();
        String type = EmbeddingSpaces.indexType(space.dimensions());
        jdbc.execute("CREATE INDEX chunk_embedding_hnsw_" + space.id() + " ON chunk_embedding USING hnsw ((embedding::"
                + type + "(" + space.dimensions() + ")) " + type + "_cosine_ops) WHERE space_id = " + space.id());
        System.out.printf("OVERLAP-INDEX-TIMING %s: chunk index built in %.1f s%n", name,
                (System.nanoTime() - t0) / 1e9);
        List<PlacedChunk> mine = index.contentOutline(new BookId(self));
        Map<UUID, PlacedChunk> mineById = mine.stream().collect(Collectors.toMap(PlacedChunk::id, c -> c));
        List<UUID> anchors = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            anchors.add(mine.get(i * mine.size() / 300).id());
        }

        for (int k : new int[] {100, 200}) {
            t0 = System.nanoTime();
            var links = stage.candidateSections(space, anchors, mineById, self, others, k);
            double search = (System.nanoTime() - t0) / 1e9;
            t0 = System.nanoTime();
            int found = stage.matchesInSections(space, anchors, links).size();
            System.out.printf("OVERLAP-INDEX-TIMING %s: K=%d: nearest chunks %.2f s, exact chunks of %d section pairs"
                    + " %.2f s (%d matches)%n", name, k, search, links.size(), (System.nanoTime() - t0) / 1e9, found);
        }
        t0 = System.nanoTime();
        int found = 0;
        for (int from = 0; from < others.size(); from += OverlapStage.BOOKS_PER_SEARCH) {
            found += stage.matches(space, anchors, others.subList(from, Math.min(others.size(),
                    from + OverlapStage.BOOKS_PER_SEARCH))).size();
        }
        System.out.printf("OVERLAP-INDEX-TIMING %s: exact single pass: %.1f s (%d matches)%n", name,
                (System.nanoTime() - t0) / 1e9, found);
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
                    SELECT gen_random_uuid(), b, n, md5(b::text || (n / 3)::text)::uuid, 'CHAPTER', 'Chapter', 'Chapter', n * 1000,
                           n * 1000, n * 1000 + 1000, 1, 1, '1', '1', 300, 'w', gen_random_uuid()::text
                    FROM unnest(?::uuid[]) b, generate_series(0, ?) n""")) {
                chunksInsert.setString(1, "{" + ids.stream().map(UUID::toString).collect(
                        java.util.stream.Collectors.joining(",")) + "}");
                chunksInsert.setInt(2, chunks - 1);
                chunksInsert.executeUpdate();
            }
            // a vector is one of 300 topic vectors plus one of 1,000 noise vectors (the vectors of a library are clustered, the
            // graph of an HNSW index is not built for unrelated vectors): cheap to make
            c.createStatement().execute("CREATE TABLE IF NOT EXISTS timing_pool AS SELECT i, (SELECT array_agg("
                    + "random()::real - 0.5) FROM generate_series(1, " + space.dimensions() + ") g WHERE i IS NOT NULL)"
                    + "::vector AS v FROM generate_series(0, 999) i");
            c.createStatement().execute("CREATE TABLE IF NOT EXISTS timing_noise AS SELECT i, (SELECT array_agg("
                    + "(random()::real - 0.5) * 0.6) FROM generate_series(1, " + space.dimensions() + ") g WHERE i IS NOT NULL)"
                    + "::vector AS v FROM generate_series(0, 999) i");
            try (java.sql.PreparedStatement vectors = c.prepareStatement("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    SELECT k.id, ?, k.book_id, pa.v + pb.v
                    FROM (SELECT id, book_id, (row_number() OVER ())::int + ? AS g FROM chunk
                          WHERE book_id = ANY (?::uuid[])) k
                    JOIN timing_pool pa ON pa.i = k.g % 300 JOIN timing_noise pb ON pb.i = (k.g / 300) % 1000""")) {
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
