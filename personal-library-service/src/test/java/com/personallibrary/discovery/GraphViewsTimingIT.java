package com.personallibrary.discovery;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.LibraryReset;
import com.personallibrary.processing.EmbeddingSpaces;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.ObjectMapper;

/**
 * Timing of the four graph reads on a seeded knowledge graph of the size of the owner's library (230 books, 28,700
 * concepts, 103,000 mentions, 23,700 relations, 2,100 overlaps, 2,900 references of which 32 resolved) and on one nine
 * times as large (2,000 books). Concepts cluster in topics, with a few concepts spoken of by many books. Run on demand:
 * {@code .\gradlew.bat timingTest --tests "*GraphViewsTimingIT"}; the numbers are printed as {@code GRAPH-TIMING}.
 */
@Tag("timing")
@AutoConfigureMockMvc
class GraphViewsTimingIT extends AbstractIntegrationTest {

    /** The whole library map (all kinds, default cut) stays under this however large the library is. */
    private static final int MAX_MAP_BYTES = 1_500_000;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingSpaces spaces;

    @Test
    void theGraphReadsAreFastOnTheLiveSizeAndOnNineTimesIt() throws Exception {
        run("live size", 230, 28_700, 103_000, 23_700, 2_100, 2_900, 32);
        run("2,000 books", 2_000, 250_000, 900_000, 205_000, 18_000, 25_000, 280);
    }

    private void run(String name, int books, int concepts, int mentions, int relations, int overlaps, int references,
            int resolved) throws Exception {
        LibraryReset.empty(jdbc);
        LibraryFixture lib = new LibraryFixture(mvc, json);
        long t0 = System.nanoTime();
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < books; i++) {
            ids.add(lib.upload("Timing graph " + i + " " + System.nanoTime(), List.of("Graph Author " + (i % 40)), List.of()));
        }
        jdbc.execute("DROP TABLE IF EXISTS tb");
        jdbc.execute("CREATE TABLE tb (n int PRIMARY KEY, id uuid)");
        for (int i = 0; i < books; i++) {
            jdbc.update("INSERT INTO tb VALUES (?, ?)", i, ids.get(i));
        }
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                SELECT id, 1, now(), 'graph-timing', 1, 0 FROM tb""");
        jdbc.update("""
                INSERT INTO book_discovery_readiness (book_id, space_key, text_generation, ready_at, gaps, skipped, parts)
                SELECT id, ?, 1, now(), 0, 0, 10 FROM tb""", spaces.active().key());
        jdbc.update("UPDATE book_card SET discovery_ready_at = now() WHERE book_id IN (SELECT id FROM tb)");
        jdbc.execute("SELECT setseed(0.42)");
        jdbc.update("""
                INSERT INTO concept (id, name, normalized_name, description)
                SELECT gen_random_uuid(), 'concept ' || n, 'concept ' || n, 'about ' || n FROM generate_series(1, ?) n""",
                concepts);
        jdbc.execute("DROP TABLE IF EXISTS tc");
        jdbc.execute("CREATE TABLE tc (n int PRIMARY KEY, id uuid)");
        jdbc.update("INSERT INTO tc SELECT row_number() OVER ()::int - 1, id FROM concept");
        int pool = concepts / 20;
        // 70% of a book's mentions are of the concepts of its topic (20 topics), 30% of the library-wide popular ones
        jdbc.update("""
                INSERT INTO concept_mention (id, concept_id, book_id, chunk_id, kind, statement, text_generation, char_start,
                    char_end, pdf_page)
                SELECT gen_random_uuid(), tc.id, tb.id, gen_random_uuid(),
                       (ARRAY['DEFINES','EXPLAINS','APPLIES','CRITIQUES','MENTIONS','MENTIONS','EXPLAINS'])[1 + (random() * 6)::int],
                       'statement', 1, g * 100, g * 100 + 50, 1 + (g % 400)
                FROM (SELECT g, (random() * ?)::int AS b, random() AS r1, random() AS r2 FROM generate_series(1, ?) g) x
                JOIN tb ON tb.n = LEAST(x.b, ? - 1)
                JOIN tc ON tc.n = CASE WHEN x.r1 < 0.7 THEN ((tb.n % 20) * ? + floor(? * power(x.r2, 2)))::int
                                       ELSE floor(? * power(x.r2, 3))::int END""",
                books, mentions, books, pool, pool, concepts);
        jdbc.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id)
                SELECT gen_random_uuid(), m1.concept_id, m2.concept_id, (ARRAY['PART_OF','PART_OF','PREREQUISITE_OF',
                       'PREREQUISITE_OF','CONTRASTS_WITH','ALTERNATIVE_TO'])[1 + (random() * 5)::int], m1.book_id,
                       gen_random_uuid()
                FROM (SELECT concept_id, book_id, row_number() OVER (PARTITION BY book_id ORDER BY random()) AS rn
                      FROM concept_mention) m1
                JOIN (SELECT concept_id, book_id, row_number() OVER (PARTITION BY book_id ORDER BY random()) AS rn
                      FROM concept_mention) m2 ON m2.book_id = m1.book_id AND m2.rn = m1.rn + 1
                WHERE m1.rn % ? = 0 AND m1.concept_id <> m2.concept_id ON CONFLICT DO NOTHING""", Math.max(1, mentions / relations));
        jdbc.update("""
                INSERT INTO book_overlap (book_a, book_b, space_id, score, shared_ratio_a, shared_ratio_b, section_pairs,
                    generation_a, generation_b)
                SELECT LEAST(x.a, x.b), GREATEST(x.a, x.b), ?, random(), random(), random(), 3, 1, 1
                FROM (SELECT a.id AS a, b.id AS b FROM (SELECT (random() * ?)::int % ? AS i, (random() * ?)::int % ? AS j
                      FROM generate_series(1, ?) g) y JOIN tb a ON a.n = y.i JOIN tb b ON b.n = y.j) x
                WHERE x.a <> x.b ON CONFLICT DO NOTHING""", spaces.active().id(), books, books, books, books, overlaps);
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                SELECT gen_random_uuid(), a.id, 'ref' || g, 'Work ' || g, 'Work ' || g,
                       CASE WHEN g <= ? THEN 'RESOLVED' ELSE 'NONE' END, CASE WHEN g <= ? THEN b.id END
                FROM (SELECT g, (random() * ?)::int % ? AS i FROM generate_series(1, ?) g) y JOIN tb a ON a.n = y.i
                JOIN tb b ON b.n = (y.g % ?)""", resolved, resolved, books, books, references, books);
        for (String t : List.of("concept_mention", "concept_relation", "concept", "book_overlap", "work_reference")) {
            jdbc.execute("ANALYZE " + t);
        }
        System.out.printf("GRAPH-TIMING [%s] seeded %d books, %d concepts, %d mentions, %d relations in %d s%n", name, books,
                jdbc.queryForObject("SELECT count(*) FROM concept", Integer.class),
                jdbc.queryForObject("SELECT count(*) FROM concept_mention", Integer.class),
                jdbc.queryForObject("SELECT count(*) FROM concept_relation", Integer.class),
                (System.nanoTime() - t0) / 1_000_000_000L);

        UUID busy = jdbc.queryForObject("SELECT book_id FROM concept_mention GROUP BY book_id ORDER BY count(*) DESC LIMIT 1",
                UUID.class);
        UUID hub = jdbc.queryForObject("""
                SELECT r.concept FROM (SELECT from_concept_id AS concept FROM concept_relation UNION ALL SELECT to_concept_id
                FROM concept_relation) r GROUP BY r.concept ORDER BY count(*) DESC LIMIT 1""", UUID.class);
        String collection = lib.post("/api/collections", "{\"name\":\"Timing " + System.nanoTime() + "\",\"kind\":\"MANUAL\"}",
                201).get("id").asString();
        for (UUID id : ids.subList(0, Math.min(40, books))) {
            lib.put("/api/collections/" + collection + "/books/" + id, "{}", 200);
        }
        time(name, "map (all kinds, perBook 8)", "/api/graph/books");
        time(name, "map (collection of 40 books)", "/api/graph/books?collectionId=" + collection);
        time(name, "map OVERLAP only", "/api/graph/books?kinds=OVERLAP");
        time(name, "map SHARED_CONCEPTS only", "/api/graph/books?kinds=SHARED_CONCEPTS");
        time(name, "map CITES only", "/api/graph/books?kinds=CITES");
        time(name, "map BUILDS_ON only", "/api/graph/books?kinds=BUILDS_ON");
        time(name, "dependencies depth 1", "/api/books/" + busy + "/dependencies");
        time(name, "dependencies depth 2", "/api/books/" + busy + "/dependencies?depth=2");
        time(name, "concept graph (60)", "/api/books/" + busy + "/concept-graph");
        time(name, "concept graph (200)", "/api/books/" + busy + "/concept-graph?limit=200");
        time(name, "neighbourhood of the most related concept", "/api/concepts/" + hub + "/neighbourhood");
        jdbc.execute("DROP TABLE tb");
        jdbc.execute("DROP TABLE tc");
    }

    private void time(String name, String what, String url) {
        Supplier<Integer> call = () -> {
            try {
                var response = mvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
                if (response.getStatus() != 200) {
                    throw new IllegalStateException(url + " answered " + response.getStatus() + " " + response.getContentAsString());
                }
                return response.getContentAsString().length();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        long t = System.nanoTime();
        int bytes = call.get();
        if (url.equals("/api/graph/books") && bytes > MAX_MAP_BYTES) {
            throw new IllegalStateException("The library map is " + bytes + " bytes, more than " + MAX_MAP_BYTES);
        }
        double first = (System.nanoTime() - t) / 1e6;
        List<Double> times = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            t = System.nanoTime();
            call.get();
            times.add((System.nanoTime() - t) / 1e6);
        }
        times.sort(Double::compare);
        System.out.printf("GRAPH-TIMING [%s] %-44s first %8.1f ms  median %8.1f ms  max %8.1f ms  (%d bytes)%n", name, what,
                first, times.get(2), times.get(4), bytes);
    }
}
