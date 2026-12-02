package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.discovery.GraphViews.ConceptRef;
import com.personallibrary.discovery.GraphViews.GraphPlace;
import com.personallibrary.discovery.GraphViews.PrerequisiteEvidence;
import com.personallibrary.knowledge.KnowledgeGraph;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * "Book B builds on book A": a concept Y that B works with (it does more than mention it) has a prerequisite X, a
 * {@code PREREQUISITE_OF} relation {@code X -> Y} as stored ({@code from} must be understood before {@code to}) that any
 * ready book states; A teaches X (a {@code DEFINES} or {@code EXPLAINS} mention) and B does not teach X itself. The weight
 * of the pair is the number of distinct such X. Computed from the graph in one statement; nothing is stored.
 */
@Component
class BuildsOn {

    /** Mention kinds that teach a concept. */
    static final String TAUGHT = "('DEFINES', 'EXPLAINS')";
    /** A concept of more than this share of the ready books says nothing about which books are alike. */
    static final double HUB_SHARE = 0.25;
    /** The fewest books a concept may have and still count, however small the library. */
    static final int HUB_FLOOR = 20;
    /** The most books a concept may have and still count: a cost guard, a concept of more books costs a pair for every two. */
    static final int HUB_CEILING = 120;
    static final int EVIDENCE_PER_EDGE = 5;

    /** @param builder the book that needs the prerequisites; {@code foundation} teaches them */
    record Pair(UUID builder, UUID foundation, int weight) {
    }

    private final JdbcClient jdbc;

    BuildsOn(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The most ready books a concept may have and still say which books are alike: {@link #HUB_SHARE} of the library,
     * at least {@link #HUB_FLOOR} and at most {@link #HUB_CEILING}.
     */
    static int hub(int readyBooks) {
        return Math.max(HUB_FLOOR, Math.min(HUB_CEILING, (int) Math.ceil(readyBooks * HUB_SHARE)));
    }

    /**
     * Every pair (B builds on A) among the {@code ready} books with at least {@code min} prerequisites, handed to
     * {@code sink} one by one. The relations are those the {@code ready} books state; a concept of more than
     * {@link #hub} books is left out.
     */
    void pairs(UUID[] ready, int min, java.util.function.Consumer<Pair> sink) {
        pairs(ready, ready, min, sink);
    }

    /** As {@link #pairs(UUID[], int, java.util.function.Consumer)}, only the pairs of two books of {@code scope}. */
    void pairs(UUID[] ready, UUID[] scope, int min, java.util.function.Consumer<Pair> sink) {
        // worked / taught: who works with and who teaches each concept the relations are about, with the number of ready
        // books that do, computed once per concept (a set join, not a probe per relation)
        var statement = jdbc.sql("""
                WITH pre AS (SELECT DISTINCT from_concept_id AS x, to_concept_id AS y FROM concept_relation
                             WHERE type = 'PREREQUISITE_OF' AND book_id = ANY (:ready)),
                     worked AS (SELECT concept_id, book_id, count(*) OVER (PARTITION BY concept_id) AS n
                                FROM (SELECT DISTINCT concept_id, book_id FROM concept_mention
                                      WHERE kind <> 'MENTIONS' AND book_id = ANY (:ready)
                                      AND concept_id IN (SELECT y FROM pre)) u),
                     taught AS (SELECT concept_id, book_id, count(*) OVER (PARTITION BY concept_id) AS n
                                FROM (SELECT DISTINCT concept_id, book_id FROM concept_mention
                                      WHERE kind IN %s AND book_id = ANY (:ready)
                                      AND concept_id IN (SELECT x FROM pre)) u)
                SELECT w.book_id, t.book_id, count(DISTINCT pre.x)
                FROM pre
                JOIN worked w ON w.concept_id = pre.y AND w.n <= :hub
                JOIN taught t ON t.concept_id = pre.x AND t.n <= :hub
                WHERE t.book_id <> w.book_id
                  AND w.book_id = ANY (:scope) AND t.book_id = ANY (:scope)
                  AND NOT EXISTS (SELECT 1 FROM taught own WHERE own.concept_id = pre.x AND own.book_id = w.book_id)
                GROUP BY w.book_id, t.book_id HAVING count(DISTINCT pre.x) >= :min""".formatted(TAUGHT))
                .param("ready", ready).param("scope", scope).param("hub", hub(ready.length)).param("min", min);
        statement.query(rs -> {
            sink.accept(new Pair(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3)));
        });
    }

    /**
     * The strongest prerequisites behind each pair (at most {@link #EVIDENCE_PER_EDGE}): the ones more ready books state
     * first, with where the foundation teaches the prerequisite and where the builder needs the concept it is for.
     */
    Map<Pair, List<PrerequisiteEvidence>> evidence(UUID[] ready, List<Pair> pairs, KnowledgeGraph knowledge) {
        Map<Pair, List<PrerequisiteEvidence>> result = new LinkedHashMap<>();
        if (pairs.isEmpty()) {
            return result;
        }
        UUID[] bs = pairs.stream().map(Pair::builder).toArray(UUID[]::new);
        UUID[] as = pairs.stream().map(Pair::foundation).toArray(UUID[]::new);
        record Row(UUID b, UUID a, UUID x, String xName, UUID y, String yName, int statedBy) {
        }
        List<Row> rows = jdbc.sql("""
                WITH edge AS (SELECT b, a FROM unnest(CAST(:bs AS uuid[]), CAST(:as AS uuid[])) AS e(b, a))
                SELECT e.b, e.a, r.x, xc.name, r.y, yc.name, r.stated
                FROM edge e
                CROSS JOIN LATERAL (SELECT DISTINCT concept_id AS x FROM concept_mention
                                    WHERE book_id = e.a AND kind IN %s) tx
                CROSS JOIN LATERAL (SELECT from_concept_id AS x, to_concept_id AS y, count(DISTINCT book_id) AS stated
                                    FROM concept_relation WHERE type = 'PREREQUISITE_OF' AND from_concept_id = tx.x
                                    AND book_id = ANY (:ready) GROUP BY from_concept_id, to_concept_id) r
                JOIN concept xc ON xc.id = r.x JOIN concept yc ON yc.id = r.y
                WHERE EXISTS (SELECT 1 FROM concept_mention s WHERE s.book_id = e.b AND s.concept_id = r.y
                              AND s.kind <> 'MENTIONS')
                  AND NOT EXISTS (SELECT 1 FROM concept_mention o WHERE o.book_id = e.b AND o.concept_id = r.x
                                  AND o.kind IN %s)""".formatted(TAUGHT, TAUGHT))
                .param("bs", bs).param("as", as).param("ready", ready)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6),
                        rs.getInt(7))).list();
        // the same concepts count as in the pairs: not those of more than the hub threshold of the ready books
        Map<UUID, Integer> teachers = booksPerConcept(ready, rows.stream().map(Row::x).distinct().toArray(UUID[]::new),
                "kind IN " + TAUGHT);
        Map<UUID, Integer> workers = booksPerConcept(ready, rows.stream().map(Row::y).distinct().toArray(UUID[]::new),
                "kind <> 'MENTIONS'");
        int hub = hub(ready.length);
        rows = rows.stream().filter(r -> teachers.getOrDefault(r.x(), 0) <= hub && workers.getOrDefault(r.y(), 0) <= hub)
                .toList();
        Set<String> wanted = new HashSet<>();
        pairs.forEach(p -> wanted.add(p.builder() + "/" + p.foundation()));
        Map<String, List<Row>> byPair = new LinkedHashMap<>();
        for (Row row : rows) {
            if (wanted.contains(row.b() + "/" + row.a())) {
                byPair.computeIfAbsent(row.b() + "/" + row.a(), k -> new ArrayList<>()).add(row);
            }
        }
        Map<String, List<Row>> top = new LinkedHashMap<>();
        Set<UUID> bookConcepts = new HashSet<>();
        for (Map.Entry<String, List<Row>> e : byPair.entrySet()) {
            List<Row> sorted = e.getValue().stream().sorted(Comparator.comparingInt(Row::statedBy).reversed()
                    .thenComparing(Row::xName).thenComparing(Row::yName).thenComparing(Row::y)).toList();
            // one row per prerequisite (the same X can serve several concepts of the builder)
            Set<UUID> seen = new HashSet<>();
            List<Row> picked = new ArrayList<>();
            for (Row r : sorted) {
                if (seen.add(r.x()) && picked.size() < EVIDENCE_PER_EDGE) {
                    picked.add(r);
                }
            }
            top.put(e.getKey(), picked);
        }
        List<UUID> pb = new ArrayList<>();
        List<UUID> pc = new ArrayList<>();
        for (List<Row> picked : top.values()) {
            for (Row r : picked) {
                pb.add(r.a());
                pc.add(r.x());
                pb.add(r.b());
                pc.add(r.y());
            }
        }
        Map<String, GraphPlace> places = places(pb, pc, knowledge);
        for (Pair pair : pairs) {
            List<PrerequisiteEvidence> list = new ArrayList<>();
            for (Row r : top.getOrDefault(pair.builder() + "/" + pair.foundation(), List.of())) {
                list.add(new PrerequisiteEvidence(new ConceptRef(r.x(), r.xName()), new ConceptRef(r.y(), r.yName()),
                        r.statedBy(), places.get(r.a() + "/" + r.x()), places.get(r.b() + "/" + r.y())));
            }
            result.put(pair, list);
        }
        return result;
    }

    /** How many of the {@code ready} books have a mention of each concept that satisfies {@code condition}. */
    private Map<UUID, Integer> booksPerConcept(UUID[] ready, UUID[] concepts, String condition) {
        Map<UUID, Integer> counts = new HashMap<>();
        if (concepts.length > 0) {
            jdbc.sql("SELECT concept_id, count(DISTINCT book_id) FROM concept_mention WHERE concept_id = ANY (:c) AND "
                    + condition + " AND book_id = ANY (:ready) GROUP BY concept_id").param("c", concepts)
                    .param("ready", ready).query((rs, n) -> counts.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        }
        return counts;
    }

    /** The strongest mention of each (book, concept), by key {@code book/concept}. */
    Map<String, GraphPlace> places(List<UUID> books, List<UUID> concepts, KnowledgeGraph knowledge) {
        Map<String, GraphPlace> places = new LinkedHashMap<>();
        if (books.isEmpty()) {
            return places;
        }
        Map<UUID, Long> generations = new LinkedHashMap<>();
        knowledge.readyBooks().forEach(b -> generations.put(b.bookId(), b.readiness().textGeneration()));
        jdbc.sql("""
                SELECT DISTINCT ON (m.book_id, m.concept_id) m.book_id, m.concept_id, m.kind, m.statement, m.pdf_page,
                       s.title, m.text_generation, m.char_start, m.char_end
                FROM unnest(CAST(:books AS uuid[]), CAST(:concepts AS uuid[])) AS w(b, c)
                JOIN concept_mention m ON m.book_id = w.b AND m.concept_id = w.c
                LEFT JOIN section s ON s.id = m.section_id
                ORDER BY m.book_id, m.concept_id, %s, m.char_start, m.id""".formatted(KIND_RANK))
                .param("books", books.toArray(UUID[]::new)).param("concepts", concepts.toArray(UUID[]::new))
                .query((rs, n) -> {
                    UUID book = rs.getObject(1, UUID.class);
                    long generation = generations.getOrDefault(book, -1L);
                    boolean current = rs.getLong(7) == generation;
                    places.put(book + "/" + rs.getObject(2, UUID.class), new GraphPlace(rs.getString(3), rs.getString(4),
                            rs.getInt(5), rs.getString(6), KnowledgeGraph.readerPath(book, rs.getInt(5),
                                    current ? rs.getLong(8) : null, current ? rs.getLong(9) : null, generation)));
                    return null;
                }).list();
        return places;
    }

    /** SQL rank of a mention kind of {@code m}: the strongest first. */
    static final String KIND_RANK = "CASE m.kind WHEN 'DEFINES' THEN 0 WHEN 'EXPLAINS' THEN 1 WHEN 'APPLIES' THEN 2"
            + " WHEN 'CRITIQUES' THEN 3 ELSE 4 END";
}
