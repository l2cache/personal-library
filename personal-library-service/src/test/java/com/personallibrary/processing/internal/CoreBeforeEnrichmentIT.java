package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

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

    @Test
    void anEnrichmentJobThatWaitedTooLongIsTakenBeforeCoreJobs() throws Exception {
        String marker = "starve-" + System.nanoTime();
        UUID first = book(marker + "a");
        while (!"DONE".equals(stageStatus(first, "EMBED"))) {
            assertThat(engine.runOne(engineOwner(), bookId(first))).isTrue();
        }
        assertThat(enrichmentStarted(first)).isZero();
        UUID second = book(marker + "b");

        // fresh enrichment job: the later book's core job goes first
        assertThat(engine.runOne()).isTrue();
        assertThat(enrichmentStarted(first)).isZero();
        assertThat(jobStatuses(second).values()).contains("DONE");

        // after the maximum wait it counts as a core job and, being older, goes first
        jdbc.update("UPDATE processing_job SET run_after = now() - interval '3 hours' WHERE book_id = ?", first);
        assertThat(engine.runOne()).isTrue();
        assertThat(enrichmentStarted(first)).isEqualTo(1);
    }

    private String engineOwner() {
        return "test-owner";
    }
}
