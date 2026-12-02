package com.personallibrary.discovery.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the ready books have in common, book against book: the pairs that share concepts and the pairs where one builds on
 * the other. Both are aggregates over every mention and relation of the library (seconds on a library of the owner's
 * size), while a screen asks for them again and again, so they are kept in memory, keyed by the version of the set of
 * ready books ({@code DiscoveryLibrary.Snapshot#version}: which books became ready when, on which text).
 *
 * <p>A read never waits for a recomputation except the very first one of the process. When the ready books changed (or the
 * aggregates are older than {@link #MAX_AGE}) the read is answered with the previous aggregates, marked {@code stale}, and one
 * background thread computes the new ones; the readers drop the pairs of books that are not in their own snapshot. Each
 * book keeps its {@link #PER_BOOK} strongest pairs of each kind (a pair is kept when it is among the strongest of either of
 * its books), so the memory is bounded by the number of books, not by the number of pairs.
 */
@Component
class BookPairs {

    static final Duration MAX_AGE = Duration.ofMinutes(15);
    /** Pairs kept per book and kind; the library map allows at most this many edges per book. */
    static final int PER_BOOK = 50;

    private static final Logger LOG = LoggerFactory.getLogger(BookPairs.class);

    /**
     * Books that share {@code shared} of the concepts that tell books apart ({@code a} has the smaller id);
     * {@code aConcepts} and {@code bConcepts} count the same concepts for each book, so {@link #jaccard()} compares like
     * with like.
     */
    record Shared(UUID a, UUID b, int shared, int aConcepts, int bConcepts) {
        double jaccard() {
            return (double) shared / Math.max(1, aConcepts + bConcepts - shared);
        }
    }

    /** All the aggregates of one set of ready books. */
    record Aggregates(String version, long builtAt, List<Shared> shared, List<BuildsOn.Pair> builds,
            Map<UUID, Integer> concepts) {
    }

    /** The aggregates to use and whether they are those of an earlier set of ready books. */
    record Result(Aggregates aggregates, boolean stale) {
    }

    /** How the aggregates of a set of ready books are computed. */
    interface Computation {
        Aggregates compute(String version, UUID[] ready);
    }

    private final Computation computation;
    private final boolean background;
    private final ExecutorService executor;
    private volatile Aggregates current;
    private volatile CompletableFuture<Void> refreshing;

    @Autowired
    BookPairs(JdbcClient jdbc, BuildsOn buildsOn,
            @Value("${personal-library.discovery.graph-aggregates-background:true}") boolean background) {
        this((version, ready) -> compute(jdbc, buildsOn, version, ready), background);
    }

    BookPairs(Computation computation, boolean background) {
        this.computation = computation;
        this.background = background;
        this.executor = background ? Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "graph-aggregates");
            t.setDaemon(true);
            return t;
        }) : null;
    }

    @PreDestroy
    void close() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /**
     * The aggregates for the ready books of {@code snapshot}: those of this very set when they are at hand, otherwise the
     * previous ones (stale) with a recomputation under way, or, only when there are none yet, computed now.
     */
    Result of(DiscoveryLibrary.Snapshot snapshot) {
        Aggregates last = current;
        if (fresh(last, snapshot.version())) {
            return new Result(last, false);
        }
        UUID[] ready = snapshot.readyIds().toArray(UUID[]::new);
        if (last == null || !background) {
            synchronized (this) {
                last = current;
                if (!fresh(last, snapshot.version())) {
                    last = computation.compute(snapshot.version(), ready);
                    current = last;
                }
                return new Result(last, false);
            }
        }
        refresh(snapshot.version(), ready);
        return new Result(last, true);
    }

    private void refresh(String version, UUID[] ready) {
        synchronized (this) {
            if (refreshing != null && !refreshing.isDone()) {
                return;
            }
            refreshing = CompletableFuture.runAsync(() -> {
                try {
                    current = computation.compute(version, ready);
                } catch (RuntimeException e) {
                    LOG.warn("The book aggregates of the graph views could not be computed; the previous ones stay", e);
                }
            }, executor);
        }
    }

    /** The recomputation under way, for tests; null when none was started. */
    CompletableFuture<Void> refreshing() {
        return refreshing;
    }

    private static boolean fresh(Aggregates a, String version) {
        return a != null && a.version().equals(version) && System.nanoTime() - a.builtAt() < MAX_AGE.toNanos();
    }

    /** Distinct concepts of every book in {@code books}. */
    static Map<UUID, Integer> concepts(JdbcClient jdbc, UUID[] books) {
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.sql("SELECT book_id, count(DISTINCT concept_id) FROM concept_mention WHERE book_id = ANY (:n) GROUP BY"
                + " book_id").param("n", books).query((rs, i) -> counts.put(rs.getObject(1, UUID.class), rs.getInt(2)))
                .list();
        return counts;
    }

    private static Aggregates compute(JdbcClient jdbc, BuildsOn buildsOn, String version, UUID[] ready) {
        List<Shared> shared = ready.length < 2 ? List.of() : shared(jdbc, ready);
        List<BuildsOn.Pair> builds = List.of();
        if (ready.length >= 2) {
            Bounded<BuildsOn.Pair> top = new Bounded<>(PER_BOOK);
            buildsOn.pairs(ready, 1, p -> top.offer(p.builder(), p.foundation(), p.weight(), p));
            builds = top.result();
        }
        return new Aggregates(version, System.nanoTime(), shared, builds, concepts(jdbc, ready));
    }

    /**
     * The pairs of books that share concepts. A concept counts when at least two and at most {@link BuildsOn#hub} of the
     * ready books speak of it: one book alone says nothing about two books, a concept of a large share of the library says
     * nothing about which two are alike.
     */
    private static List<Shared> shared(JdbcClient jdbc, UUID[] ready) {
        Bounded<Shared> top = new Bounded<>(PER_BOOK);
        jdbc.sql("""
                WITH bc AS (SELECT book_id, concept_id FROM concept_mention WHERE book_id = ANY (:n)
                            GROUP BY book_id, concept_id),
                     pop AS (SELECT concept_id FROM bc GROUP BY concept_id HAVING count(*) BETWEEN 2 AND :hub),
                     own AS (SELECT bc.book_id, count(*) AS n FROM bc JOIN pop ON pop.concept_id = bc.concept_id
                             GROUP BY bc.book_id)
                SELECT a.book_id, b.book_id, count(*), oa.n, ob.n
                FROM bc a JOIN pop ON pop.concept_id = a.concept_id
                    JOIN bc b ON b.concept_id = a.concept_id AND b.book_id > a.book_id
                    JOIN own oa ON oa.book_id = a.book_id JOIN own ob ON ob.book_id = b.book_id
                GROUP BY a.book_id, b.book_id, oa.n, ob.n HAVING count(*) >= :min""").param("n", ready)
                .param("hub", BuildsOn.hub(ready.length)).param("min", LibraryMapReader.MIN_SHARED_CONCEPTS)
                .query(rs -> {
                    Shared s = new Shared(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                            rs.getInt(4), rs.getInt(5));
                    top.offer(s.a(), s.b(), s.jaccard(), s);
                });
        return top.result();
    }

    /**
     * Keeps, for each book, its {@code k} strongest pairs; a pair stays while it is among the strongest of either book.
     * Memory is at most {@code 2 * k} pairs per book however many pairs are offered.
     */
    static final class Bounded<T> {

        private static final class Entry<T> {
            final UUID a;
            final UUID b;
            final double score;
            final T item;
            int holders;

            Entry(UUID a, UUID b, double score, T item) {
                this.a = a;
                this.b = b;
                this.score = score;
                this.item = item;
            }
        }

        /** The weakest first; equal scores are ordered by ids so the choice does not depend on the order offered. */
        private static final Comparator<Entry<?>> WEAKEST_FIRST = Comparator.<Entry<?>>comparingDouble(e -> e.score)
                .thenComparing(e -> e.b, Comparator.reverseOrder()).thenComparing(e -> e.a, Comparator.reverseOrder());

        private final int k;
        private final Map<UUID, PriorityQueue<Entry<T>>> heaps = new HashMap<>();

        Bounded(int k) {
            this.k = k;
        }

        void offer(UUID a, UUID b, double score, T item) {
            Entry<T> entry = new Entry<>(a, b, score, item);
            keep(a, entry);
            keep(b, entry);
        }

        private void keep(UUID book, Entry<T> entry) {
            PriorityQueue<Entry<T>> heap = heaps.computeIfAbsent(book, x -> new PriorityQueue<>(WEAKEST_FIRST));
            if (heap.size() < k) {
                heap.add(entry);
                entry.holders++;
            } else if (WEAKEST_FIRST.compare(heap.peek(), entry) < 0) {
                heap.poll().holders--;
                heap.add(entry);
                entry.holders++;
            }
        }

        List<T> result() {
            Map<Entry<T>, Boolean> distinct = new java.util.IdentityHashMap<>();
            heaps.values().forEach(h -> h.forEach(e -> {
                if (e.holders > 0) {
                    distinct.put(e, Boolean.TRUE);
                }
            }));
            List<Entry<T>> entries = new ArrayList<>(distinct.keySet());
            entries.sort(WEAKEST_FIRST.reversed());
            return entries.stream().map(e -> e.item).toList();
        }
    }
}
