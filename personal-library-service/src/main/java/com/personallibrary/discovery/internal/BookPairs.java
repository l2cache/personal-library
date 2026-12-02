package com.personallibrary.discovery.internal;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the ready books have in common, book against book: the pairs that share concepts and the pairs where one builds on
 * the other. Both are aggregates over every mention and relation of the library (seconds on a library of the owner's
 * size), while a screen asks for them again and again, so they are kept in memory for as long as the set of ready books
 * is the same. A book's concepts and relations change only while it is not ready (its readiness row is written when it
 * becomes ready again, with a new {@code ready_at}, and removed when it stops being ready or is deleted), so the readiness
 * rows are the version of the aggregates; they are also dropped after {@link #MAX_AGE}, as a safety net. The first read
 * after a change pays for the computation, and concurrent first reads wait for the one that computes.
 */
@Component
class BookPairs {

    static final Duration MAX_AGE = Duration.ofMinutes(15);

    /** Books that share {@code shared} concepts ({@code a} has the smaller id). */
    record Shared(UUID a, UUID b, int shared) {
    }

    /** All the aggregates of one set of ready books. */
    record Aggregates(String version, long builtAt, List<Shared> shared, Map<UUID, Integer> concepts,
            List<BuildsOn.Pair> builds) {
    }

    private final JdbcClient jdbc;
    private final BuildsOn buildsOn;
    private volatile Aggregates current;

    BookPairs(JdbcClient jdbc, BuildsOn buildsOn) {
        this.jdbc = jdbc;
        this.buildsOn = buildsOn;
    }

    /** The aggregates over {@code ready}, computed now when the ready books changed or the last ones are old. */
    Aggregates of(UUID[] ready) {
        String version = version();
        Aggregates last = current;
        if (fresh(last, version)) {
            return last;
        }
        synchronized (this) {
            last = current;
            if (fresh(last, version)) {
                return last;
            }
            Aggregates built = new Aggregates(version, System.nanoTime(), shared(ready), concepts(ready),
                    ready.length < 2 ? List.of() : buildsOn.pairs(ready, ready, ready, 1));
            current = built;
            return built;
        }
    }

    private static boolean fresh(Aggregates a, String version) {
        return a != null && a.version().equals(version) && System.nanoTime() - a.builtAt() < MAX_AGE.toNanos();
    }

    private String version() {
        return jdbc.sql("""
                SELECT coalesce(md5(string_agg(r.book_id::text || '@' || r.ready_at::text || '@' || r.text_generation, ','
                                               ORDER BY r.book_id)), '')
                FROM book_discovery_readiness r""").query(String.class).single();
    }

    /** Distinct concepts of every book in {@code books}. */
    static Map<UUID, Integer> concepts(JdbcClient jdbc, UUID[] books) {
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.sql("SELECT book_id, count(DISTINCT concept_id) FROM concept_mention WHERE book_id = ANY (:n) GROUP BY"
                + " book_id").param("n", books).query((rs, i) -> counts.put(rs.getObject(1, UUID.class), rs.getInt(2)))
                .list();
        return counts;
    }

    private Map<UUID, Integer> concepts(UUID[] ready) {
        return concepts(jdbc, ready);
    }

    private List<Shared> shared(UUID[] ready) {
        return jdbc.sql("""
                WITH bc AS (SELECT book_id, concept_id FROM concept_mention WHERE book_id = ANY (:n)
                            GROUP BY book_id, concept_id),
                     pop AS (SELECT concept_id FROM bc GROUP BY concept_id HAVING count(*) BETWEEN 2 AND :hub)
                SELECT a.book_id, b.book_id, count(*)
                FROM bc a JOIN pop ON pop.concept_id = a.concept_id
                    JOIN bc b ON b.concept_id = a.concept_id AND b.book_id > a.book_id
                GROUP BY a.book_id, b.book_id HAVING count(*) >= :min""").param("n", ready)
                .param("hub", BuildsOn.HUB_BOOKS).param("min", LibraryMapReader.MIN_SHARED_CONCEPTS)
                .query((rs, i) -> new Shared(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3)))
                .list();
    }
}
