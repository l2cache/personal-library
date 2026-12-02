package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Books whose OVERLAP runs side by side compare every pair of books exactly once: all of them have finished their
 * candidate search against an empty library when the first one commits, and the books that commit later find the earlier
 * ones ready and compare them before they commit.
 */
class OverlapConcurrencyIT extends AbstractKnowledgeIT {

    private static final Pattern COMPARED = Pattern.compile("with \\d+ of (\\d+) other books");

    @Autowired
    OverlapStage stage;
    @Autowired
    KnowledgeProperties properties;

    @AfterEach
    void reset() {
        stage.beforeCommit = null;
        properties.setOverlapConcurrency(KnowledgeProperties.DEFAULT_OVERLAP_CONCURRENCY);
        properties.setOverlapSearch(KnowledgeProperties.OverlapSearch.INDEX);
    }

    @Test
    void booksReadyTogetherAreComparedExactlyOnceWhateverTheOrder() throws Exception {
        exactlyOnce(6, KnowledgeProperties.OverlapSearch.INDEX);
    }

    @Test
    void theExactSearchComparesEveryPairExactlyOnceToo() throws Exception {
        exactlyOnce(4, KnowledgeProperties.OverlapSearch.EXACT);
    }

    private void exactlyOnce(int n, KnowledgeProperties.OverlapSearch search) throws Exception {
        properties.setOverlapConcurrency(n);
        properties.setOverlapSearch(search);
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        List<UUID> books = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            books.add(book("Together " + i + " " + suffix, null,
                    chapter("Shared " + i, shared, lore(150, "t" + i + "x")), chapter("Only " + i, lore(900, "o" + i))));
            jdbc.update("UPDATE processing_job SET run_after = now() + interval '1 day' WHERE book_id = ? AND stage ="
                    + " 'OVERLAP'", books.get(i));
        }
        engine.runUntilIdle();
        assertThat(count("SELECT count(*) FROM book_discovery_readiness")).isZero();
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE stage = 'OVERLAP'");

        // every run has compared with the empty library before any of them commits
        CountDownLatch together = new CountDownLatch(n);
        Set<UUID> held = ConcurrentHashMap.newKeySet();
        stage.beforeCommit = book -> {
            if (held.add(book)) {
                together.countDown();
                try {
                    assertThat(together.await(60, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<CompletableFuture<Integer>> runs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                runs.add(CompletableFuture.supplyAsync(() -> engine.runUntilIdle(), pool));
            }
            for (CompletableFuture<Integer> run : runs) {
                run.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        int pairs = n * (n - 1) / 2;
        int comparisons = 0;
        for (UUID book : books) {
            assertThat(stageStatus(book, "OVERLAP")).isEqualTo("DONE");
            Matcher m = COMPARED.matcher(stageSummary(book, "OVERLAP"));
            assertThat(m.find()).as(stageSummary(book, "OVERLAP")).isTrue();
            comparisons += Integer.parseInt(m.group(1));
        }
        assertThat(comparisons).as("every pair is compared by one of its two books, not by both and not by neither")
                .isEqualTo(pairs);
        assertThat(count("SELECT count(*) FROM book_overlap")).isEqualTo(pairs);
        assertThat(count("SELECT count(*) FROM section_overlap")).isEqualTo(pairs);
        assertThat(count("SELECT count(*) FROM book_discovery_readiness")).isEqualTo(n);
    }
}
