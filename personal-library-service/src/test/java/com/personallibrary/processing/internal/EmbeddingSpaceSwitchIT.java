package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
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
 * Switching the embedding space: stub space A (1,024 dimensions) to stub space B (1,536): retrieval stays on A until
 * every book and every concept is embedded in B, then B answers; both indexes exist and A keeps its vectors.
 */
class EmbeddingSpaceSwitchIT extends AbstractSectionIT {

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

    private void concept(String name) {
        jdbc.update("INSERT INTO concept (id, name, normalized_name, description) VALUES (?, ?, ?, 'about it')",
                UUID.randomUUID(), name, name.toLowerCase());
        int a = jdbc.queryForObject("SELECT id FROM embedding_space WHERE key = ?", Integer.class, A);
        jdbc.update("""
                INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding)
                SELECT id, ?, 'h', array_fill(0.5::real, ARRAY[1024])::vector FROM concept WHERE normalized_name = ?""",
                a, name.toLowerCase());
    }

    private String lastQueryModel() {
        return jdbc.queryForObject("SELECT model_requested FROM llm_call WHERE role = 'embeddings' ORDER BY started_at DESC "
                + "LIMIT 1", String.class);
    }

    private int embedCalls() {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'EMBED_CHUNKS'", Integer.class);
    }

    @Test
    void retrievalUsesTheOldSpaceUntilTheBackfillIsCompleteThenTheNewOne() throws Exception {
        UUID one = book("switch-one-" + System.nanoTime());
        UUID two = book("switch-two-" + System.nanoTime());
        engine.runUntilIdle();
        concept("Alpha concept");
        concept("Beta concept");
        assertThat(spaces.active().key()).isEqualTo(A);

        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(A)).andExpect(jsonPath("$.backfillingKey").value(B))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].status").value("BACKFILLING"))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].backfill.booksReady").value(0))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].backfill.booksTotal").value(2))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].backfill.parts[0].name").value("concepts"))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].backfill.parts[0].done").value(0))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].backfill.parts[0].total")
                        .value(jdbc.queryForObject("SELECT count(*) FROM concept", Integer.class)));
        assertThat(((Number) jdbc.queryForObject("""
                SELECT (SELECT sum(token_count) FROM chunk) """, Number.class)).longValue()).isPositive();

        // while B fills: questions are still answered from A, and the card still says ready in A
        assertThat(spaces.active().key()).isEqualTo(A);
        search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3));
        assertThat(lastQueryModel()).isEqualTo("stub");
        assertThat(jdbc.queryForObject("SELECT questions_space FROM book_card WHERE book_id = ?", String.class, one))
                .isEqualTo(A);

        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(B);
        assertThat(spaces.backfilling()).isEmpty();
        search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3));
        assertThat(lastQueryModel()).isEqualTo("stub-wide");
        for (UUID book : List.of(one, two)) {
            assertThat(jdbc.queryForObject("SELECT questions_space FROM book_card WHERE book_id = ?", String.class,
                    book)).isEqualTo(B);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                    WHERE b.book_id = ? AND b.ready_at IS NOT NULL""", Integer.class, book)).isEqualTo(2);
        }
        // both indexes exist; A keeps every vector
        for (String key : List.of(A, B)) {
            int id = jdbc.queryForObject("SELECT id FROM embedding_space WHERE key = ?", Integer.class, key);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = ?", Integer.class,
                    "chunk_embedding_hnsw_" + id)).isEqualTo(1);
        }
        int chunks = jdbc.queryForObject("SELECT count(*) FROM chunk", Integer.class);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM chunk_embedding e JOIN embedding_space s ON s.id = e.space_id
                WHERE s.key = ?""", Integer.class, A)).isEqualTo(chunks);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM concept_embedding e JOIN embedding_space s ON s.id = e.space_id
                WHERE s.key = ?""", Integer.class, B)).isEqualTo(jdbc.queryForObject("SELECT count(*) FROM concept", Integer.class));
        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(B))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + A + "')].status").value("INACTIVE"))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].booksReady").value(2));
    }

    /** Stage to the time its job finished, for the stages other than EMBED. */
    private java.util.Map<String, java.time.Instant> finishedTimes(UUID book) {
        java.util.Map<String, java.time.Instant> times = new java.util.TreeMap<>();
        jdbc.query("SELECT stage, finished_at FROM processing_job WHERE book_id = ? AND stage <> 'EMBED'",
                rs -> {
                    times.put(rs.getString(1), rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant());
                }, book);
        return times;
    }

    private int callsOtherThanEmbeddings() {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE role <> 'embeddings'", Integer.class);
    }

    @Test
    void aSwitchOnlyFillsTheNewSpaceAndNoStageBehindEmbedRunsAgain() throws Exception {
        UUID one = book("fill-one-" + System.nanoTime());
        UUID two = book("fill-two-" + System.nanoTime());
        engine.runUntilIdle();
        java.util.Map<String, java.time.Instant> beforeOne = finishedTimes(one);
        java.util.Map<String, java.time.Instant> beforeTwo = finishedTimes(two);
        assertThat(beforeOne.keySet()).contains("CLASSIFY", "EXTRACT_KNOWLEDGE", "LINK_KNOWLEDGE", "OVERLAP");
        assertThat(beforeOne.values()).doesNotContainNull();
        int others = callsOtherThanEmbeddings();
        List<String> tagsBefore = jdbc.queryForList(
                "SELECT book_id || ':' || tag_id || ':' || source FROM book_tag ORDER BY 1", String.class);

        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(B);
        assertThat(finishedTimes(one)).isEqualTo(beforeOne);
        assertThat(finishedTimes(two)).isEqualTo(beforeTwo);
        assertThat(callsOtherThanEmbeddings()).isEqualTo(others);
        assertThat(jdbc.queryForList("SELECT book_id || ':' || tag_id || ':' || source FROM book_tag ORDER BY 1",
                String.class)).isEqualTo(tagsBefore);
        assertThat(jdbc.queryForObject("SELECT status FROM processing_job WHERE book_id = ? AND stage = 'EMBED'",
                String.class, one)).isEqualTo("DONE");
    }

    @Test
    void reprocessingABooksTextStillRunsTheStagesBehindIt() throws Exception {
        UUID one = book("again-" + System.nanoTime());
        engine.runUntilIdle();
        java.util.Map<String, java.time.Instant> before = finishedTimes(one);

        // a real change of the text: one chunk of the book has to be made (and embedded) again
        jdbc.update("DELETE FROM chunk WHERE id = (SELECT id FROM chunk WHERE book_id = ? ORDER BY ordinal LIMIT 1)",
                one);
        engine.rerun(bookId(one), com.personallibrary.processing.StageKey.CHUNK, false);
        engine.runUntilIdle();

        java.util.Map<String, java.time.Instant> after = finishedTimes(one);
        for (String stage : List.of("CHUNK", "CLASSIFY", "EXTRACT_KNOWLEDGE", "LINK_KNOWLEDGE", "OVERLAP")) {
            assertThat(after.get(stage)).as(stage).isAfter(before.get(stage));
        }
    }

    @Test
    void embedStoringVectorsTheActiveSpaceLackedQueuesTheStagesBehindItAgain() throws Exception {
        UUID one = book("late-vectors-" + System.nanoTime());
        engine.runUntilIdle();
        java.util.Map<String, java.time.Instant> before = finishedTimes(one);
        // the stages behind EMBED finished, then vectors of the active space were stored after them (as a retried
        // EMBED does): the derivation is from stored rows, so it needs no memory of the earlier run
        jdbc.update("""
                DELETE FROM chunk_embedding WHERE chunk_id = (SELECT id FROM chunk WHERE book_id = ?
                    ORDER BY ordinal LIMIT 1) AND space_id = (SELECT id FROM embedding_space WHERE key = ?)""",
                one, A);

        runAgain(one, "EMBED");

        java.util.Map<String, java.time.Instant> after = finishedTimes(one);
        assertThat(after.get("CLASSIFY")).isAfter(before.get("CLASSIFY"));
        assertThat(after.get("EXTRACT_KNOWLEDGE")).isAfter(before.get("EXTRACT_KNOWLEDGE"));
    }

    @Test
    void switchingBackToASpaceThatHoldsEverythingCostsNoRequest() throws Exception {
        book("back-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        engine.runUntilIdle();
        assertThat(spaces.active().key()).isEqualTo(B);
        int calls = embedCalls();

        mvc.perform(post("/api/embedding-spaces/stub/stub/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(A)).andExpect(jsonPath("$.backfillingKey").doesNotExist());

        assertThat(embedCalls()).isEqualTo(calls);
        assertThat(spaces.active().key()).isEqualTo(A);
    }

    @Test
    void aBookUploadedWhileTheSwitchRunsIsEmbeddedInBothSpaces() throws Exception {
        book("before-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());
        UUID late = book("late-" + System.nanoTime());

        // the new book is processed first: it is embedded in both spaces, and the switch is not complete yet
        engine.runUntilIdle(bookId(late));
        assertThat(spaces.active().key()).isEqualTo(A);
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(B);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM book_embedding_state WHERE book_id = ? AND ready_at IS NOT NULL""",
                Integer.class, late)).isEqualTo(2);
    }

    @Test
    void aSwitchCanBeEndedAndKeepsWhatItHolds() throws Exception {
        book("cancel-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(post("/api/embedding-spaces/stub/stub-wide/activate")).andExpect(status().isOk());

        mvc.perform(post("/api/embedding-spaces/backfill/cancel")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(A)).andExpect(jsonPath("$.backfillingKey").doesNotExist())
                .andExpect(jsonPath("$.spaces[?(@.key=='" + B + "')].status").value("INACTIVE"));
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(A);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM chunk_embedding e JOIN embedding_space s ON s.id = e.space_id WHERE s.key = ?""",
                Integer.class, B)).isZero();
    }

    @Test
    void nothingStartsASwitchWithoutTheOwnerAndUnknownOrUncallableSpacesAreRefused() throws Exception {
        book("none-" + System.nanoTime());
        engine.runUntilIdle();
        assertThat(spaces.backfilling()).isEmpty();

        mvc.perform(post("/api/embedding-spaces/nobody/none/activate")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_UNKNOWN"));
        // the stub profile answers every real vendor with the stub: those spaces cannot be called as themselves
        mvc.perform(post("/api/embedding-spaces/voyage/voyage-4/activate")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_UNAVAILABLE"));
        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.spaces[?(@.key=='voyage/voyage-4')].callable").value(false))
                .andExpect(jsonPath("$.spaces[?(@.key=='voyage/voyage-4')].status")
                        .value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.not("ACTIVE"))));
        assertThat(spaces.backfilling()).isEmpty();
    }

    @Test
    void aSpaceAbove2000DimensionsIsSwitchedToWithAHalfvecIndexAndSearchedThroughIt() throws Exception {
        String huge = "stub/stub-huge";
        UUID one = book("huge-one-" + System.nanoTime());
        engine.runUntilIdle();
        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.spaces[?(@.key=='" + huge + "')].callable").value(true))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + huge + "')].dimensions").value(3072));

        mvc.perform(post("/api/embedding-spaces/stub/stub-huge/activate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.backfillingKey").value(huge));
        engine.runUntilIdle();

        assertThat(spaces.active().key()).isEqualTo(huge);
        int id = jdbc.queryForObject("SELECT id FROM embedding_space WHERE key = ?", Integer.class, huge);
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class,
                "chunk_embedding_hnsw_" + id)).contains("halfvec(3072)").contains("halfvec_cosine_ops");
        assertThat(jdbc.queryForObject("SELECT vector_dims(embedding) FROM chunk_embedding WHERE space_id = ? LIMIT 1",
                Integer.class, id)).isEqualTo(3072);
        // approximate (index) and exact search both answer in the new space
        assertThat(search.vector(PassageScope.library(), "service boundaries", SearchOptions.of(3))).isNotEmpty();
        assertThat(lastQueryModel()).isEqualTo("stub-huge");
        assertThat(jdbc.queryForObject("SELECT questions_space FROM book_card WHERE book_id = ?", String.class, one))
                .isEqualTo(huge);
    }

    @Test
    void aModelBeyondTheIndexLimitIsRefusedWith400AndNeverA500() throws Exception {
        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.spaces[?(@.key=='stub/stub-colossal')].callable").value(false))
                .andExpect(jsonPath("$.spaces[?(@.key=='stub/stub-colossal')].unavailableReason")
                        .value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("5000"))));
        mvc.perform(post("/api/embedding-spaces/stub/stub-colossal/activate")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMBEDDING_SPACE_TOO_LARGE"));
        assertThat(spaces.backfilling()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM embedding_space WHERE key = 'stub/stub-colossal'",
                Integer.class)).isZero();
    }
}
