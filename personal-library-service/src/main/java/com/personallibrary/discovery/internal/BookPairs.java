package com.personallibrary.discovery.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the ready books have in common, book against book: the pairs that share concepts, the pairs where one builds on
 * the other, the overlaps and the citations. The first two are aggregates over every mention and relation of the library
 * (seconds on a library of the owner's size), while a screen asks for them again and again, so all four are kept in
 * memory, keyed by the version of the set of ready books ({@code DiscoveryLibrary.Snapshot#version}: which books became
 * ready when, on which text).
 *
 * <p>A read never waits for a recomputation except the very first one of the process (which {@link #warm} starts at
 * startup). When the ready books changed (or the aggregates are older than {@link #MAX_AGE}) the read is answered with the
 * previous aggregates, marked {@code stale}, and one background thread computes the new ones; the readers drop the pairs of
 * books that are not in their own snapshot. After a failed recomputation the next one starts only after a back-off of 30 to
 * 60 seconds, so a database that is down is not asked again on every read. Each book keeps its {@link #PER_BOOK} strongest
 * pairs of each kind (a pair is kept when it is among the strongest of either of its books; a builds-on pair when it is
 * among the strongest of its builder or of its foundation, so the builders of a book are not crowded out by its
 * foundations), so the memory is bounded by the number of books, not by the number of pairs.
 *
 * <p>A map of a part of the library (a collection or category) is not served from these bounded lists, which may hold a
 * book's strongest pairs with books outside the part: {@link #scoped} computes the pairs among the books of the part with
 * the same rules (the popularity of a concept is still taken over all ready books) and keeps the result for the next read.
 */
@Component
class BookPairs {

    static final Duration MAX_AGE = Duration.ofMinutes(15);
    /** Pairs kept per book and kind; the library map allows at most this many edges per book. */
    static final int PER_BOOK = 50;
    /** After a failed background computation no new one starts for 30 to 60 seconds. */
    static final Duration BACKOFF_MIN = Duration.ofSeconds(30);
    static final Duration BACKOFF_MAX = Duration.ofSeconds(60);
    /** Aggregates of a part of the library kept (one per collection or category asked for lately). */
    static final int SCOPED_KEPT = 16;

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

    /** Two books with overlapping sections ({@code a} has the smaller id). */
    record Overlap(UUID a, UUID b, double score, int sectionPairs) {
    }

    /** {@code references} works of {@code citing} are {@code cited}; the works are named {@code mentions} times. */
    record Cite(UUID citing, UUID cited, int references, int mentions) {
    }

    /**
     * All the aggregates of one set of ready books. {@code overlaps} and {@code cites} are null in the aggregates of a part
     * of the library, which the reader reads from the tables.
     */
    record Aggregates(String version, long builtAt, List<Shared> shared, List<BuildsOn.Pair> builds,
            Map<UUID, Integer> concepts, List<Overlap> overlaps, List<Cite> cites) {
    }

    /** The aggregates to use and whether they are those of an earlier set of ready books. */
    record Result(Aggregates aggregates, boolean stale) {
    }

    /** How the aggregates of a set of ready books are computed. */
    interface Computation {
        Aggregates compute(String version, UUID[] ready);
    }

    /** How the aggregates of some of the ready books ({@code scope}) are computed. */
    interface ScopedComputation {
        Aggregates compute(String version, UUID[] ready, UUID[] scope);
    }

    private record ScopeKey(String version, List<UUID> scope) {
    }

    private final Computation computation;
    private final ScopedComputation scopedComputation;
    private final boolean background;
    private final LongSupplier clock;
    private final long backoffNanos;
    private final ExecutorService executor;
    private final Map<ScopeKey, Aggregates> scopedCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ScopeKey, Aggregates> eldest) {
            return size() > SCOPED_KEPT;
        }
    };
    private volatile Aggregates current;
    private volatile CompletableFuture<Void> refreshing;
    private volatile long failedAt;
    private volatile boolean failed;
    private volatile Throwable lastError;

    @Autowired
    BookPairs(JdbcClient jdbc, BuildsOn buildsOn,
            @Value("${personal-library.discovery.graph-aggregates-background:true}") boolean background) {
        this((version, ready) -> compute(jdbc, buildsOn, version, ready, ready, true),
                (version, ready, scope) -> compute(jdbc, buildsOn, version, ready, scope, false), background,
                System::nanoTime, Duration.ofNanos(ThreadLocalRandom.current().nextLong(BACKOFF_MIN.toNanos(),
                        BACKOFF_MAX.toNanos() + 1)));
    }

    BookPairs(Computation computation, boolean background) {
        this(computation, (v, ready, scope) -> {
            throw new UnsupportedOperationException();
        }, background, System::nanoTime, BACKOFF_MIN);
    }

    BookPairs(Computation computation, ScopedComputation scoped, boolean background, LongSupplier clock,
            Duration backoff) {
        this.computation = computation;
        this.scopedComputation = scoped;
        this.background = background;
        this.clock = clock;
        this.backoffNanos = backoff.toNanos();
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
     * Computes the aggregates of the books ready now in the background, so the first read of the screen finds them. Does
     * nothing when the aggregates are computed on the request.
     */
    void warm(Supplier<DiscoveryLibrary.Snapshot> snapshot) {
        if (!background) {
            return;
        }
        executor.execute(() -> {
            try {
                DiscoveryLibrary.Snapshot s = snapshot.get();
                if (s.ready().size() > 1) {
                    of(s);
                }
            } catch (RuntimeException | Error e) {
                LOG.warn("The book aggregates of the graph views could not be warmed up; the first read computes them", e);
            }
        });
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
                    if (failed && clock.getAsLong() - failedAt < backoffNanos) {
                        // the computation that this read would run failed a moment ago: not tried again on every read
                        throw new IllegalStateException("The book aggregates of the graph views could not be computed a"
                                + " moment ago; the next attempt is made after the back-off", lastError);
                    }
                    try {
                        last = computation.compute(snapshot.version(), ready);
                    } catch (RuntimeException | Error e) {
                        failedAt = clock.getAsLong();
                        failed = true;
                        lastError = e;
                        throw e;
                    }
                    failed = false;
                    current = last;
                }
                return new Result(last, false);
            }
        }
        refresh(snapshot.version(), ready);
        return new Result(last, true);
    }

    /**
     * The pairs among {@code scope}, some of the ready books of {@code snapshot}: computed from the tables for this very
     * set of ready books (never stale) and kept for the next read of the same part.
     */
    Aggregates scoped(DiscoveryLibrary.Snapshot snapshot, UUID[] scope) {
        ScopeKey key = new ScopeKey(snapshot.version(), List.of(scope));
        synchronized (scopedCache) {
            Aggregates kept = scopedCache.get(key);
            if (kept != null && clock.getAsLong() - kept.builtAt() < MAX_AGE.toNanos()) {
                return kept;
            }
            Aggregates computed = scopedComputation.compute(snapshot.version(),
                    snapshot.readyIds().toArray(UUID[]::new), scope);
            scopedCache.put(key, computed);
            return computed;
        }
    }

    private void refresh(String version, UUID[] ready) {
        synchronized (this) {
            if (refreshing != null && !refreshing.isDone()) {
                return;
            }
            if (failed && clock.getAsLong() - failedAt < backoffNanos) {
                return;
            }
            refreshing = CompletableFuture.runAsync(() -> {
                try {
                    current = computation.compute(version, ready);
                    failed = false;
                } catch (RuntimeException | Error e) {
                    failedAt = clock.getAsLong();
                    failed = true;
                    lastError = e;
                    LOG.warn("The book aggregates of the graph views could not be computed; the previous ones stay and the"
                            + " next attempt is not made before {} seconds", backoffNanos / 1_000_000_000L, e);
                    if (e instanceof Error error) {
                        throw error;
                    }
                }
            }, executor);
        }
    }

    /** The recomputation under way, for tests; null when none was started. */
    CompletableFuture<Void> refreshing() {
        return refreshing;
    }

    private boolean fresh(Aggregates a, String version) {
        return a != null && a.version().equals(version) && clock.getAsLong() - a.builtAt() < MAX_AGE.toNanos();
    }

    /** Distinct concepts of every book in {@code books}. */
    static Map<UUID, Integer> concepts(JdbcClient jdbc, UUID[] books) {
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.sql("SELECT book_id, count(DISTINCT concept_id) FROM concept_mention WHERE book_id = ANY (:n) GROUP BY"
                + " book_id").param("n", books).query((rs, i) -> counts.put(rs.getObject(1, UUID.class), rs.getInt(2)))
                .list();
        return counts;
    }

    /**
     * The aggregates of {@code scope} among the {@code ready} books; {@code whole} when {@code scope} is all of them, then
     * the overlaps and citations are included.
     */
    private static Aggregates compute(JdbcClient jdbc, BuildsOn buildsOn, String version, UUID[] ready, UUID[] scope,
            boolean whole) {
        List<Shared> shared = scope.length < 2 ? List.of() : shared(jdbc, ready, scope);
        List<BuildsOn.Pair> builds = List.of();
        if (scope.length >= 2) {
            Bounded<BuildsOn.Pair> asBuilder = new Bounded<>(PER_BOOK);
            Bounded<BuildsOn.Pair> asFoundation = new Bounded<>(PER_BOOK);
            buildsOn.pairs(ready, scope, 1, p -> {
                asBuilder.offerFor(p.builder(), p.builder(), p.foundation(), p.weight(), p);
                asFoundation.offerFor(p.foundation(), p.builder(), p.foundation(), p.weight(), p);
            });
            Set<BuildsOn.Pair> union = new LinkedHashSet<>(asBuilder.result());
            union.addAll(asFoundation.result());
            builds = union.stream().sorted(Comparator.comparingInt(BuildsOn.Pair::weight).reversed()
                    .thenComparing(BuildsOn.Pair::builder).thenComparing(BuildsOn.Pair::foundation)).toList();
        }
        List<Overlap> overlaps = null;
        List<Cite> cites = null;
        if (whole) {
            overlaps = scope.length < 2 ? List.of() : boundedOverlaps(overlaps(jdbc, scope));
            cites = scope.length < 2 ? List.of() : cites(jdbc, scope);
        }
        return new Aggregates(version, System.nanoTime(), shared, builds, concepts(jdbc, scope), overlaps, cites);
    }

    private static List<Overlap> boundedOverlaps(List<Overlap> all) {
        Bounded<Overlap> top = new Bounded<>(PER_BOOK);
        all.forEach(o -> top.offer(o.a(), o.b(), o.score(), o));
        return top.result();
    }

    /** The overlaps with a score among {@code books}. */
    static List<Overlap> overlaps(JdbcClient jdbc, UUID[] books) {
        return jdbc.sql("""
                SELECT book_a, book_b, score, section_pairs FROM book_overlap
                WHERE book_a = ANY (:n) AND book_b = ANY (:n) AND score > 0""").param("n", books)
                .query((rs, i) -> new Overlap(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getDouble(3),
                        rs.getInt(4))).list();
    }

    /** The resolved references of a book to another of {@code books}. */
    static List<Cite> cites(JdbcClient jdbc, UUID[] books) {
        return jdbc.sql("""
                SELECT r.citing_book_id, r.resolved_book_id, count(DISTINCT r.id),
                       (SELECT count(*) FROM work_reference_mention m JOIN work_reference r2 ON r2.id = m.work_reference_id
                        WHERE r2.citing_book_id = r.citing_book_id AND r2.resolved_book_id = r.resolved_book_id)
                FROM work_reference r
                WHERE r.resolution = 'RESOLVED' AND r.citing_book_id = ANY (:n) AND r.resolved_book_id = ANY (:n)
                  AND r.citing_book_id <> r.resolved_book_id GROUP BY r.citing_book_id, r.resolved_book_id""")
                .param("n", books).query((rs, i) -> new Cite(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getInt(3), rs.getInt(4))).list();
    }

    /**
     * The pairs of {@code scope} books that share concepts. A concept counts when at least two and at most
     * {@link BuildsOn#hub} of the {@code ready} books speak of it: one book alone says nothing about two books, a concept
     * of a large share of the library says nothing about which two are alike. The popularity of a concept is always the
     * one among all ready books, so a book has the same pairs in a part of the library as in the whole.
     */
    private static List<Shared> shared(JdbcClient jdbc, UUID[] ready, UUID[] scope) {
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
                WHERE a.book_id = ANY (:scope) AND b.book_id = ANY (:scope)
                GROUP BY a.book_id, b.book_id, oa.n, ob.n HAVING count(*) >= :min""").param("n", ready)
                .param("scope", scope).param("hub", BuildsOn.hub(ready.length))
                .param("min", LibraryMapReader.MIN_SHARED_CONCEPTS).query(rs -> {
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

        /** Offers the pair {@code (a, b)} to the strongest of {@code book} only (a directed pair kept by one end). */
        void offerFor(UUID book, UUID a, UUID b, double score, T item) {
            keep(book, new Entry<>(a, b, score, item));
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
