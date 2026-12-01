package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The claim takes a runnable core job of any book before an enrichment job of any book, unless the enrichment job has
 * waited longer than {@code enrichment-max-wait}.
 */
class CoreBeforeEnrichmentIT extends AbstractSectionIT {

    private UUID book(String marker) throws Exception {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        List<TocBooks.Bookmark> outline = new ArrayList<>();
        for (int p = 1; p <= 8; p++) {
            pages.add(TocBooks.prose(p));
            if (p % 4 == 1) {
                outline.add(new TocBooks.Bookmark("Part " + p, 1, p));
            }
        }
        return upload(TocBooks.build(marker, pages, outline, List.of()));
    }

    private Set<String> enrichment() {
        return registry.enrichmentStages().stream().map(k -> k.value()).collect(Collectors.toSet());
    }

    /** Enrichment jobs of the book that are no longer PENDING (running or finished). */
    private long enrichmentStarted(UUID id) {
        return jobStatuses(id).entrySet().stream()
                .filter(e -> enrichment().contains(e.getKey()) && !e.getValue().equals("PENDING")).count();
    }

    @Test
    void everyBookIsCoreReadyBeforeAnyEnrichmentStageStarts() throws Exception {
        String marker = "core-first-" + System.nanoTime();
        List<UUID> books = List.of(book(marker + "a"), book(marker + "b"), book(marker + "c"));

        int steps = 0;
        while (engine.runOne()) {
            steps++;
            boolean anyEnrichment = books.stream().anyMatch(id -> enrichmentStarted(id) > 0);
            if (anyEnrichment) {
                // the first enrichment job ran: no core job of any book was left to run
                for (UUID id : books) {
                    assertThat(stageStatus(id, "EMBED")).as("EMBED of %s at step %d", id, steps).isEqualTo("DONE");
                }
                break;
            }
        }
        assertThat(books.stream().mapToLong(this::enrichmentStarted).sum()).isPositive();

        engine.runUntilIdle();
        for (UUID id : books) {
            assertThat(jobStatuses(id).values()).containsOnly("DONE", "SKIPPED");
        }
    }

    @Autowired
    JobRepository jobs;

    /** Runs the first book up to its core-ready state; returns it with a later book queued behind it. */
    private UUID[] coreReadyThenLaterBook(String marker) throws Exception {
        UUID first = book(marker + "a");
        while (!"DONE".equals(stageStatus(first, "EMBED"))) {
            assertThat(engine.runOne(engine.defaultOwner(), bookId(first))).isTrue();
        }
        assertThat(enrichmentStarted(first)).isZero();
        return new UUID[] {first, book(marker + "b")};
    }

    private void backdate(UUID book, String column) {
        jdbc.update("UPDATE processing_job SET " + column + " = now() - interval '3 hours' WHERE book_id = ?", book);
    }

    private boolean hasRunnableSince(UUID book, String stage) {
        return jdbc.queryForObject("SELECT runnable_since IS NOT NULL FROM processing_job WHERE book_id = ? AND stage = ?",
                Boolean.class, book, stage);
    }

    @Test
    void runnableSinceIsSetWhenThePredecessorsFinishAndClearedWhenAPredecessorIsQueuedAgain() throws Exception {
        UUID id = book("since-" + System.nanoTime());
        // right after the upload an enrichment job waits for its predecessors
        assertThat(hasRunnableSince(id, "SUMMARIZE")).isFalse();
        assertThat(hasRunnableSince(id, "COVER")).isTrue();

        while (!"DONE".equals(stageStatus(id, "EMBED"))) {
            assertThat(engine.runOne(engine.defaultOwner(), bookId(id))).isTrue();
        }
        assertThat(hasRunnableSince(id, "SUMMARIZE")).isTrue();
        assertThat(hasRunnableSince(id, "CLASSIFY")).isTrue();
        assertThat(hasRunnableSince(id, "LINK_KNOWLEDGE")).as("waits for EXTRACT_KNOWLEDGE").isFalse();

        // CHUNK is queued again: SUMMARIZE waits for it and has no value
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now(), finished_at = NULL "
                + "WHERE book_id = ? AND stage = 'CHUNK'", id);
        engine.refresh(bookId(id));
        assertThat(hasRunnableSince(id, "SUMMARIZE")).isFalse();
    }

    @Test
    void anEnrichmentJobThatWaitedTooLongIsTakenBeforeCoreJobs() throws Exception {
        UUID[] books = coreReadyThenLaterBook("starve-" + System.nanoTime());
        UUID first = books[0];
        UUID second = books[1];

        // fresh enrichment job: the later book's core job goes first
        assertThat(engine.runOne()).isTrue();
        assertThat(enrichmentStarted(first)).isZero();
        assertThat(jobStatuses(second).values()).contains("DONE");

        // the job was created long ago, but its predecessors finished just now (a long core phase): still core first
        backdate(first, "run_after");
        assertThat(engine.runOne()).isTrue();
        assertThat(enrichmentStarted(first)).isZero();

        // runnable for longer than the maximum wait: it counts as a core job and, being older, goes first
        backdate(first, "runnable_since");
        assertThat(engine.runOne()).isTrue();
        assertThat(enrichmentStarted(first)).isEqualTo(1);
    }

    @Test
    void aZeroMaximumWaitNeverPromotesEnrichment() throws Exception {
        UUID[] books = coreReadyThenLaterBook("nopromote-" + System.nanoTime());
        backdate(books[0], "run_after");
        backdate(books[0], "runnable_since");

        var claimed = jobs.claim(engine.defaultOwner(), java.time.Duration.ofSeconds(60), registry.predecessors(),
                registry.softPredecessors(), registry.tolerantOfOwnerDecision(), registry.enrichmentStages(),
                java.time.Duration.ZERO, versions(), null);

        assertThat(claimed).isPresent();
        assertThat(claimed.get().bookId()).isEqualTo(bookId(books[1]));
        assertThat(enrichment()).doesNotContain(claimed.get().stage().value());
    }

    @Test
    void anEnrichmentJobWhoseLeaseExpiredIsTakenBackWhenNoCoreJobIsRunnable() throws Exception {
        UUID id = book("lease-" + System.nanoTime());
        while (!"DONE".equals(stageStatus(id, "EMBED"))) {
            assertThat(engine.runOne()).isTrue();
        }
        jdbc.update("""
                UPDATE processing_job SET status = 'RUNNING', claims = 1, lease_owner = 'dead-worker',
                    lease_until = now() - interval '1 minute'
                WHERE book_id = ? AND stage = 'SUMMARIZE'""", id);

        engine.runUntilIdle();

        assertThat(stageStatus(id, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT reclaims FROM processing_job WHERE book_id = ? AND stage = 'SUMMARIZE'",
                Integer.class, id)).isEqualTo(1);
    }

    private java.util.Map<com.personallibrary.processing.StageKey, Integer> versions() {
        var result = new java.util.LinkedHashMap<com.personallibrary.processing.StageKey, Integer>();
        registry.order().forEach(key -> result.put(key, registry.version(key)));
        return result;
    }
}
