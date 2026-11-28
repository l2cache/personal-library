package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Each embedding space has its own HNSW index, and vectors of two spaces are never compared. */
class EmbeddingSpaceIndexIT extends AbstractIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PassageSearch search;
    @Autowired
    EmbeddingSpaces spaces;

    @Test
    void registeringTheActiveSpaceCreatesItsPartialHnswIndex() {
        EmbeddingSpace active = spaces.active();
        String definition = jdbc.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class, "chunk_embedding_hnsw_" + active.id());
        assertThat(definition).contains("USING hnsw").contains("vector(" + active.dimensions() + ")")
                .contains("space_id = " + active.id());
        assertThat(spaces.active().id()).isEqualTo(active.id());
    }

    @Test
    void aLibraryWideSearchIsAnsweredFromTheIndexOfItsSpaceAndSpacesNeverMix() {
        String a = "test/space-a-" + System.nanoTime();
        String b = "test/space-b-" + System.nanoTime();
        int spaceA = SeededPassages.space(jdbc, a, 4);
        int spaceB = SeededPassages.space(jdbc, b, 4);
        UUID book = SeededPassages.book(jdbc);
        // The same four chunks are embedded in both spaces, but in space B the vectors are mirrored: the chunk that
        // is nearest to the query in A is the farthest in B.
        UUID[] chunks = new UUID[4];
        String[] inA = {"[1,0,0,0]", "[0.7,0.7,0,0]", "[0,1,0,0]", "[-1,0,0,0]"};
        String[] inB = {"[-1,0,0,0]", "[0,1,0,0]", "[0.7,0.7,0,0]", "[1,0,0,0]"};
        for (int i = 0; i < 4; i++) {
            chunks[i] = SeededPassages.chunk(jdbc, book, i, "CHAPTER", "passage " + i, spaceA, inA[i]);
            jdbc.update("INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding) VALUES (?, ?, ?, "
                    + "CAST(? AS vector))", chunks[i], spaceB, book, inB[i]);
        }
        SeededPassages.state(jdbc, book, spaceA, 1, true);
        jdbc.update("INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)"
                + " VALUES (?, ?, 4, 4, now())", book, spaceB);
        float[] query = {1, 0, 0, 0};

        List<Passage> inSpaceA = search.vector(PassageScope.books(List.of(book)), query, SearchOptions.of(4).inSpace(a));
        List<Passage> inSpaceB = search.vector(PassageScope.books(List.of(book)), query, SearchOptions.of(4).inSpace(b));

        assertThat(inSpaceA).extracting(Passage::chunkId).containsExactly(chunks[0], chunks[1], chunks[2], chunks[3]);
        assertThat(inSpaceB).extracting(Passage::chunkId).containsExactly(chunks[3], chunks[2], chunks[1], chunks[0]);
        assertThat(inSpaceA.get(0).score()).isEqualTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(inSpaceB.get(0).score()).isEqualTo(1.0, org.assertj.core.data.Offset.offset(1e-6));

        // the statement a library-wide search runs is answered from the space's own index
        for (int[] space : new int[][] {{spaceA}, {spaceB}}) {
            String plan = jdbc.execute((java.sql.Connection c) -> {
                c.setAutoCommit(false);
                try (var st = c.createStatement()) {
                    st.execute("SET LOCAL enable_seqscan = off");
                    st.execute("SET LOCAL enable_sort = off"); // only the HNSW index can deliver the order
                    var rs = st.executeQuery("EXPLAIN SELECT ce.chunk_id FROM chunk_embedding ce WHERE ce.space_id = "
                            + space[0] + " ORDER BY (ce.embedding::vector(4)) <=> '[1,0,0,0]'::vector(4) LIMIT 3");
                    StringBuilder text = new StringBuilder();
                    while (rs.next()) {
                        text.append(rs.getString(1)).append(" | ");
                    }
                    c.rollback();
                    return text.toString();
                }
            });
            assertThat(plan).contains("chunk_embedding_hnsw_" + space[0]);
        }
    }

    @Test
    void aQueryVectorOfAnotherSpacesSizeIsRefusedAndAnUnknownSpaceIsAnError() {
        String key = "test/six-" + System.nanoTime();
        SeededPassages.space(jdbc, key, 6);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> search.vector(PassageScope.library(), new float[] {1, 0, 0, 0}, SearchOptions.of(3).inSpace(key)))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> search.vector(PassageScope.library(),
                new float[] {1, 0, 0, 0}, SearchOptions.of(3).inSpace("nope/none")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
