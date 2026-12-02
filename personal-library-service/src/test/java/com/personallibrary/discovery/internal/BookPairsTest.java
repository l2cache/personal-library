package com.personallibrary.discovery.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryCoverage;

import org.junit.jupiter.api.Test;

class BookPairsTest {

    private static DiscoveryLibrary.Snapshot snapshot(String version) {
        return new DiscoveryLibrary.Snapshot(List.of(), Map.of(), new DiscoveryCoverage(0, 0, 0, 0, List.of()), version);
    }

    private static BookPairs.Aggregates aggregates(String version) {
        return new BookPairs.Aggregates(version, System.nanoTime(), List.of(), List.of(), Map.of(), List.of(), List.of());
    }

    @Test
    void theFirstReadComputesAndTheNextOnesOfTheSameBooksReuse() {
        AtomicInteger computed = new AtomicInteger();
        BookPairs pairs = new BookPairs((v, ready) -> {
            computed.incrementAndGet();
            return aggregates(v);
        }, true);

        BookPairs.Result first = pairs.of(snapshot("v1"));
        BookPairs.Result second = pairs.of(snapshot("v1"));

        assertThat(first.stale()).isFalse();
        assertThat(second.stale()).isFalse();
        assertThat(computed).hasValue(1);
        pairs.close();
    }

    @Test
    void aChangeOfTheReadyBooksIsAnsweredWithTheEarlierAggregatesWhileOneThreadComputesTheNewOnes() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger computed = new AtomicInteger();
        BookPairs pairs = new BookPairs((v, ready) -> {
            computed.incrementAndGet();
            if (v.equals("v2")) {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            return aggregates(v);
        }, true);
        pairs.of(snapshot("v1"));

        BookPairs.Result during = pairs.of(snapshot("v2"));
        BookPairs.Result again = pairs.of(snapshot("v2"));

        assertThat(during.stale()).isTrue();
        assertThat(during.aggregates().version()).isEqualTo("v1");
        assertThat(again.stale()).isTrue();
        release.countDown();
        pairs.refreshing().get(30, TimeUnit.SECONDS);
        BookPairs.Result after = pairs.of(snapshot("v2"));
        assertThat(after.stale()).isFalse();
        assertThat(after.aggregates().version()).isEqualTo("v2");
        assertThat(computed).as("v1 once, v2 once however many reads came while it was computed").hasValue(2);
        pairs.close();
    }

    @Test
    void aFailedRecomputationKeepsTheEarlierAggregatesAndIsTriedAgainAfterTheBackoff() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        AtomicLong now = new AtomicLong(1_000_000_000_000L);
        BookPairs pairs = new BookPairs((v, ready) -> {
            if (v.equals("v2") && attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("database unavailable");
            }
            return new BookPairs.Aggregates(v, now.get(), List.of(), List.of(), Map.of(), List.of(), List.of());
        }, (v, ready, scope) -> aggregates(v), true, now::get, Duration.ofSeconds(45));
        pairs.of(snapshot("v1"));

        BookPairs.Result failed = pairs.of(snapshot("v2"));
        pairs.refreshing().get(30, TimeUnit.SECONDS);
        now.addAndGet(Duration.ofSeconds(46).toNanos());
        BookPairs.Result retry = pairs.of(snapshot("v2"));
        pairs.refreshing().get(30, TimeUnit.SECONDS);

        assertThat(failed.stale()).isTrue();
        assertThat(retry.stale()).isTrue();
        assertThat(pairs.of(snapshot("v2")).stale()).isFalse();
        pairs.close();
    }

    @Test
    void afterAFailedRecomputationNoNewOneStartsBeforeTheBackoffIsOver() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        AtomicLong now = new AtomicLong(1_000_000_000_000L);
        BookPairs pairs = new BookPairs((v, ready) -> {
            if (v.equals("v2")) {
                attempts.incrementAndGet();
                throw new IllegalStateException("database unavailable");
            }
            return new BookPairs.Aggregates(v, now.get(), List.of(), List.of(), Map.of(), List.of(), List.of());
        }, (v, ready, scope) -> aggregates(v), true, now::get, Duration.ofSeconds(45));
        pairs.of(snapshot("v1"));

        pairs.of(snapshot("v2"));
        pairs.refreshing().get(30, TimeUnit.SECONDS);
        for (int i = 0; i < 5; i++) {
            pairs.of(snapshot("v2"));
        }
        assertThat(attempts).as("the reads in the back-off do not recompute").hasValue(1);
        now.addAndGet(Duration.ofSeconds(46).toNanos());
        pairs.of(snapshot("v2"));
        pairs.refreshing().get(30, TimeUnit.SECONDS);

        assertThat(attempts).hasValue(2);
        pairs.close();
    }

    @Test
    void whenTheFirstComputationFailsTheReadsWithinTheBackoffDoNotComputeAgain() {
        AtomicInteger attempts = new AtomicInteger();
        AtomicLong now = new AtomicLong(1_000_000_000_000L);
        BookPairs pairs = new BookPairs((v, ready) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("database unavailable");
            }
            return new BookPairs.Aggregates(v, now.get(), List.of(), List.of(), Map.of(), List.of(), List.of());
        }, (v, ready, scope) -> aggregates(v), false, now::get, Duration.ofSeconds(45));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> pairs.of(snapshot("v1"))).hasMessage("database unavailable");
        for (int i = 0; i < 5; i++) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> pairs.of(snapshot("v1")))
                    .hasMessageContaining("back-off").hasRootCauseMessage("database unavailable");
        }
        assertThat(attempts).as("the reads in the back-off do not recompute").hasValue(1);
        now.addAndGet(Duration.ofSeconds(46).toNanos());

        assertThat(pairs.of(snapshot("v1")).stale()).isFalse();
        assertThat(attempts).hasValue(2);
    }

    @Test
    void aPartOfTheLibraryIsComputedOnceForTheSameBooksAndAFreshSetOfReadyBooks() {
        AtomicInteger scopedRuns = new AtomicInteger();
        BookPairs pairs = new BookPairs((v, ready) -> aggregates(v), (v, ready, scope) -> {
            scopedRuns.incrementAndGet();
            return aggregates(v);
        }, false, System::nanoTime, Duration.ofSeconds(30));
        UUID[] scope = {new UUID(0, 1), new UUID(0, 2)};

        pairs.scoped(snapshot("v1"), scope);
        pairs.scoped(snapshot("v1"), scope);
        pairs.scoped(snapshot("v2"), scope);

        assertThat(scopedRuns).hasValue(2);
    }

    @Test
    void directedPairsAreKeptByTheirBuilderAndByTheirFoundationSoBuildersAreNotCrowdedOut() {
        UUID foundation = new UUID(0, 1);
        BookPairs.Bounded<String> asBuilder = new BookPairs.Bounded<>(1);
        BookPairs.Bounded<String> asFoundation = new BookPairs.Bounded<>(1);
        // the foundation builds on a strong book itself, and two weaker books build on it
        UUID below = new UUID(0, 9);
        asBuilder.offerFor(foundation, foundation, below, 0.9, "foundation builds on below");
        asFoundation.offerFor(below, foundation, below, 0.9, "foundation builds on below");
        asBuilder.offerFor(new UUID(0, 2), new UUID(0, 2), foundation, 0.2, "two builds on foundation");
        asFoundation.offerFor(foundation, new UUID(0, 2), foundation, 0.2, "two builds on foundation");

        assertThat(asFoundation.result()).contains("two builds on foundation");
        assertThat(asBuilder.result()).contains("foundation builds on below", "two builds on foundation");
    }

    @Test
    void withoutABackgroundThreadTheReadComputesWhatChanged() {
        BookPairs pairs = new BookPairs((v, ready) -> aggregates(v), false);
        pairs.of(snapshot("v1"));

        BookPairs.Result result = pairs.of(snapshot("v2"));

        assertThat(result.stale()).isFalse();
        assertThat(result.aggregates().version()).isEqualTo("v2");
    }

    @Test
    void eachBookKeepsItsStrongestPairsAndAPairStaysWhileEitherBookKeepsIt() {
        UUID hub = new UUID(0, 1);
        BookPairs.Bounded<String> top = new BookPairs.Bounded<>(2);
        // the hub book has three pairs, only its two strongest fit; the weakest is the first choice of its partner
        top.offer(hub, new UUID(0, 2), 0.9, "strong");
        top.offer(hub, new UUID(0, 3), 0.8, "middle");
        top.offer(hub, new UUID(0, 4), 0.1, "weak");
        top.offer(new UUID(0, 5), new UUID(0, 6), 0.05, "elsewhere");

        List<String> kept = top.result();

        assertThat(kept).containsExactly("strong", "middle", "weak", "elsewhere").hasSize(4);
        top.offer(hub, new UUID(0, 7), 0.7, "newer");
        // "weak" is now outside the hub's two strongest but it is the only pair of book 4: it stays
        assertThat(top.result()).contains("weak");
        // book 4's only pair is dropped when it is beaten at both ends
        BookPairs.Bounded<String> small = new BookPairs.Bounded<>(1);
        small.offer(hub, new UUID(0, 4), 0.1, "weak");
        small.offer(hub, new UUID(0, 2), 0.9, "strong");
        small.offer(new UUID(0, 4), new UUID(0, 8), 0.5, "other");
        assertThat(small.result()).containsExactlyInAnyOrder("strong", "other");
    }

    @Test
    void theHubThresholdGrowsWithTheLibraryBetweenAFloorAndACeiling() {
        assertThat(BuildsOn.hub(5)).isEqualTo(BuildsOn.HUB_FLOOR);
        assertThat(BuildsOn.hub(230)).isEqualTo(58);
        assertThat(BuildsOn.hub(100_000)).isEqualTo(BuildsOn.HUB_CEILING);
    }
}
