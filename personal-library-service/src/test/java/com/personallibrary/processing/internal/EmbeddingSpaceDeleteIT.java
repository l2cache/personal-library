package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.PassageScope;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.SearchOptions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Deleting an inactive embedding space: its vectors, states and index go, the active space and its search are not
 * touched, the space can be filled again; the active and the filling space and an unknown one are refused.
 */
class EmbeddingSpaceDeleteIT extends AbstractSectionIT {

    private static final String A = "stub/stub";
    private static final String B = "stub/stub-wide";

    @Autowired
    PassageSearch search;
    @Autowired
    EmbeddingSpaces spaces;

    @AfterEach
    void backToA() {
        jdbc.update("UPDATE embedding_space SET status = 'INACTIVE' WHERE status <> 'INACTIVE'");
        jdbc.update("UPDATE embedding_space SET status = 'ACTIVE' WHERE key = ?", A);
        // a test that deleted a space took its index away; the next test starts with both spaces indexed
        for (String key : List.of(A, B)) {
            Integer id = jdbc.queryForList("SELECT id FROM embedding_space WHERE key = ?", Integer.class, key).stream()
                    .findFirst().orElse(null);
            if (id != null) {
                int dimensions = key.equals(A) ? 1024 : 1536;
                jdbc.execute("CREATE INDEX IF NOT EXISTS chunk_embedding_hnsw_" + id + " ON chunk_embedding USING hnsw"
                        + " ((embedding::vector(" + dimensions + ")) vector_cosine_ops) WHERE space_id = " + id);
            }
        }
    }

    private UUID book(String marker) throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= 12; p++) {
            pages.add(TocBooks.prose(p));
            if (p % 4 == 1) {
                outline.add(new TocBooks.Bookmark("Part " + p, 1, p));
            }
        }
        return upload(TocBooks.build(marker, pages, outline, List.of()));
    }

    private int id(String key) {
        return jdbc.queryForObject("SELECT id FROM embedding_space WHERE key = ?", Integer.class, key);
    }

    private int count(String table, String key) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE space_id = ?", Integer.class, id(key));
    }

    private boolean hasIndex(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = ?", Integer.class,
                "chunk_embedding_hnsw_" + id(key)) == 1;
    }

    private void conceptAndTag(String name, String key, int dimensions) {
        UUID concept = UUID.randomUUID();
        UUID tag = UUID.randomUUID();
        jdbc.update("INSERT INTO concept (id, name, normalized_name, description) VALUES (?, ?, ?, 'about it')",
                concept, name, name.toLowerCase());
        jdbc.update("INSERT INTO tag (id, name, normalized_name, origin) VALUES (?, ?, ?, 'USER')", tag, name,
                name.toLowerCase());
        jdbc.update("INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding) VALUES (?, ?, 'h',"
                + " array_fill(0.5::real, ARRAY[" + dimensions + "])::vector)", concept, id(key));
        jdbc.update("INSERT INTO tag_embedding (tag_id, space_id, text_hash, embedding) VALUES (?, ?, 'h',"
                + " array_fill(0.5::real, ARRAY[" + dimensions + "])::vector)", tag, id(key));
    }

    @Test
    void deletingAnInactiveSpaceFreesItWhileTheActiveSpaceIsUntouchedAndItCanBeFilledAgain() throws Exception {
        book("del-one-" + System.nanoTime());
        book("del-two-" + System.nanoTime());
        engine.runUntilIdle();
        conceptAndTag("Delete concept " + System.nanoTime(), A, 1024);
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        engine.runUntilIdle();
        assertThat(spaces.active().key()).isEqualTo(B);
        conceptAndTag("Wide concept " + System.nanoTime(), B, 1536);

        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk", Integer.class);
        assertThat(count("chunk_embedding", A)).isEqualTo(chunks);
        int concepts = count("concept_embedding", A);
        assertThat(concepts).isPositive();
        int tags = count("tag_embedding", A);
        assertThat(tags).isPositive();
        int bChunks = count("chunk_embedding", B);
        int bConcepts = count("concept_embedding", B);
        int bStates = count("book_embedding_state", B);
        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.spaces[?(@.key=='" + A + "')].holdsVectors").value(true))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].holdsVectors").value(false));
        mvc.perform(get("/api/embedding-spaces/stub/stub/holdings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.chunkVectors").value(chunks))
                .andExpect(jsonPath("$.conceptVectors").value(concepts))
                .andExpect(jsonPath("$.tagVectors").value(tags)).andExpect(jsonPath("$.approxBytes").isNumber());
        mvc.perform(get("/api/embedding-spaces/nobody/nothing/holdings")).andExpect(status().isNotFound());
        assertThat(hasIndex(A)).isTrue();

        mvc.perform(delete("/api/embedding-spaces/stub/stub")).andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value(A)).andExpect(jsonPath("$.deleted.chunkVectors").value(chunks))
                .andExpect(jsonPath("$.deleted.conceptVectors").value(concepts))
                .andExpect(jsonPath("$.overview.activeKey").value(B))
                .andExpect(jsonPath("$.overview.spaces[?(@.key=='" + A + "')].holdsVectors").value(false));

        for (String table : List.of("chunk_embedding", "concept_embedding", "tag_embedding", "book_embedding_state")) {
            assertThat(count(table, A)).as(table).isZero();
        }
        assertThat(hasIndex(A)).isFalse();
        // the active space is untouched and still answers
        assertThat(count("chunk_embedding", B)).isEqualTo(bChunks);
        assertThat(count("concept_embedding", B)).isEqualTo(bConcepts);
        assertThat(count("book_embedding_state", B)).isEqualTo(bStates);
        assertThat(count("tag_embedding", B)).isPositive();
        assertThat(hasIndex(B)).isTrue();
        assertThat(search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3))).isNotEmpty();

        // switching back embeds the library again, into a fresh index
        int callsBefore = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'EMBED_CHUNKS'",
                Integer.class);
        mvc.perform(post("/api/embedding-spaces/stub/stub/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.backfillingKey").value(A));
        engine.runUntilIdle();
        assertThat(spaces.active().key()).isEqualTo(A);
        assertThat(count("chunk_embedding", A)).isEqualTo(chunks);
        assertThat(count("book_embedding_state", A)).isEqualTo(2);
        assertThat(hasIndex(A)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'EMBED_CHUNKS'", Integer.class))
                .isGreaterThan(callsBefore);
        assertThat(search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3))).isNotEmpty();
    }

    @Test
    void theActiveTheFillingAndAnUnknownSpaceAreRefused() throws Exception {
        book("refuse-" + System.nanoTime());
        engine.runUntilIdle();
        int before = count("chunk_embedding", A);
        assertThat(before).isPositive();

        mvc.perform(delete("/api/embedding-spaces/stub/stub")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_ACTIVE"));

        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.backfillingKey").value(B));
        mvc.perform(delete("/api/embedding-spaces/stub/stub-wide")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_BACKFILLING"));
        mvc.perform(delete("/api/embedding-spaces/stub/stub")).andExpect(status().isConflict());

        mvc.perform(delete("/api/embedding-spaces/nobody/nothing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_UNKNOWN"));
        assertThat(count("chunk_embedding", A)).isEqualTo(before);
    }

    @Test
    void aSpaceLeftPartlyFilledByACancelledSwitchCanBeDeleted() throws Exception {
        book("partial-one-" + System.nanoTime());
        engine.runUntilIdle();
        conceptAndTag("Partial concept " + System.nanoTime(), A, 1024);
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        engine.runUntilIdle();
        assertThat(spaces.active().key()).isEqualTo(B);
        conceptAndTag("Partial wide " + System.nanoTime(), B, 1536);
        // a book added while A is inactive is embedded in B only; a switch back to A is cancelled before it fills
        book("partial-two-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(post("/api/embedding-spaces/stub/stub/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.backfillingKey").value(A));
        mvc.perform(post("/api/embedding-spaces/backfill/cancel")).andExpect(status().isOk());
        int held = count("chunk_embedding", A);
        assertThat(held).isPositive().isLessThan(count("chunk_embedding", B));

        mvc.perform(delete("/api/embedding-spaces/stub/stub")).andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted.chunkVectors").value(held));
        for (String table : List.of("chunk_embedding", "concept_embedding", "tag_embedding", "book_embedding_state")) {
            assertThat(count(table, A)).as(table).isZero();
            assertThat(count(table, B)).as(table + " of the active space").isPositive();
        }
    }

    @Test
    void vectorsGoneWhileTheirStatesRemainDoNotMakeTheSpaceLookReady() throws Exception {
        book("interrupted-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        engine.runUntilIdle();
        assertThat(spaces.active().key()).isEqualTo(B);
        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk", Integer.class);
        // a deletion that was interrupted (or vectors removed by hand): the vectors are gone, the ready states are not
        jdbc.update("DELETE FROM chunk_embedding WHERE space_id = ?", id(A));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_embedding_state WHERE space_id = ? AND ready_at IS NOT NULL",
                Integer.class, id(A))).isPositive();

        mvc.perform(post("/api/embedding-spaces/stub/stub/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(B)).andExpect(jsonPath("$.backfillingKey").value(A));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_embedding_state WHERE space_id = ? AND ready_at IS NOT NULL",
                Integer.class, id(A))).isZero();
        int calls = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'EMBED_CHUNKS'", Integer.class);
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(A);
        assertThat(count("chunk_embedding", A)).isEqualTo(chunks);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'EMBED_CHUNKS'", Integer.class))
                .isGreaterThan(calls);
        assertThat(search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3))).isNotEmpty();
    }
}
