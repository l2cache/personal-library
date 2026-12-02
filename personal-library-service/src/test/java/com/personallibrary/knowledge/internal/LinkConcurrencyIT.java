package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Books whose LINK_KNOWLEDGE runs side by side end with the concepts and merges they would have if they had run one after
 * the other, in the order they committed: all of them have decided against the library as it was before any of them
 * committed (the runs are held just before the commit), and then commit one after the other, each finding what the earlier
 * ones made.
 */
class LinkConcurrencyIT extends AbstractKnowledgeIT {

    @Autowired
    LinkKnowledgeStage stage;
    @Autowired
    KnowledgeProperties properties;

    @AfterEach
    void reset() {
        stage.beforeCommit = null;
        stage.afterCommit = null;
        stage.recheck = true;
        properties.setLinkConcurrency(KnowledgeProperties.DEFAULT_LINK_CONCURRENCY);
    }

    /** The books: two of them name "Builders" at once, three name something that is "Builders", two name "Gardening". */
    private List<UUID> books(String suffix) throws Exception {
        knowledge.sameAs.put("constructors", "Builders");
        knowledge.sameAs.put("initialisers", "Builders");
        List<UUID> books = new ArrayList<>();
        books.add(book("Link A " + suffix, null, chapter("A", prose(900, "builders", "factories"))));
        books.add(book("Link B " + suffix, null, chapter("B", prose(900, "constructors", "factories"))));
        books.add(book("Link C " + suffix, null, chapter("C", prose(900, "builders", "gardening"))));
        books.add(book("Link D " + suffix, null, chapter("D", prose(900, "gardening", "initialisers"))));
        return books;
    }

    @Test
    void booksLinkedTogetherEndWithWhatTheyWouldHaveOneAfterTheOther() throws Exception {
        List<UUID> books = books(Long.toString(System.nanoTime()));
        holdLink(books);
        engine.runUntilIdle(); // the extraction of every book
        Set<String> together = linkTogether(books, true);

        assertThat(books.stream().map(b -> stageSummary(b, "LINK_KNOWLEDGE")).toList())
                .as("the names that the books committed before it changed were decided again")
                .anyMatch(s -> s.contains("decided again at the commit"));
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'builders'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).as("merged").isZero();
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'initialisers'")).as("merged").isZero();
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'gardening'")).isEqualTo(1);

        // the same books, one after the other in the order they committed, in an empty graph
        jdbc.update("DELETE FROM concept");
        properties.setLinkConcurrency(1);
        stage.beforeCommit = null;
        Set<String> serial = linkOneByOne(books);

        assertThat(together).isNotEmpty().isEqualTo(serial);
        assertThat(books.stream().map(b -> stageSummary(b, "LINK_KNOWLEDGE")).toList())
                .noneMatch(s -> s.contains("decided again at the commit"));
    }

    @Test
    void withoutTheCheckTheCommitsLoseTheMerge() throws Exception {
        knowledge.sameAs.put("constructors", "Builders");
        String suffix = Long.toString(System.nanoTime());
        List<UUID> books = new ArrayList<>();
        books.add(book("Lost A " + suffix, null, chapter("A", prose(900, "builders"))));
        books.add(book("Lost B " + suffix, null, chapter("B", prose(900, "constructors"))));
        holdLink(books);
        engine.runUntilIdle();
        stage.recheck = false;

        Set<String> together = linkTogether(books, true);

        // what the check prevents: the second book was decided against a library without "Builders" and says "new"
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isEqualTo(1);
        assertThat(together).anyMatch(s -> s.contains("|constructors|NEW|constructors"));
    }

    // ---------------------------------------------------------------------------------------------------- runs

    private void holdLink(List<UUID> books) {
        for (UUID b : books) {
            jdbc.update("UPDATE processing_job SET run_after = now() + interval '1 day' WHERE book_id = ? AND stage ="
                    + " 'LINK_KNOWLEDGE'", b);
        }
    }

    /** Runs the LINK_KNOWLEDGE of every book at the same time; they commit in the order of the list. */
    private Set<String> linkTogether(List<UUID> books, boolean ordered) throws Exception {
        int n = books.size();
        properties.setLinkConcurrency(n);
        assertThat(count("SELECT count(*) FROM concept")).isZero();
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE stage = 'LINK_KNOWLEDGE'");
        CountDownLatch together = new CountDownLatch(n);
        Set<UUID> held = ConcurrentHashMap.newKeySet();
        // book i commits when book i - 1 has: every run has decided against the empty library before the first commit
        List<CountDownLatch> turn = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            turn.add(new CountDownLatch(ordered && i > 0 ? 1 : 0));
        }
        Map<UUID, Integer> position = new ConcurrentHashMap<>();
        for (int i = 0; i < n; i++) {
            position.put(books.get(i), i);
        }
        stage.beforeCommit = book -> {
            if (!held.add(book)) {
                return;
            }
            together.countDown();
            try {
                assertThat(together.await(60, TimeUnit.SECONDS)).isTrue();
                assertThat(turn.get(position.get(book)).await(60, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        stage.afterCommit = book -> {
            int next = position.get(book) + 1;
            if (next < n) {
                turn.get(next).countDown();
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
        for (UUID book : books) {
            assertThat(stageStatus(book, "LINK_KNOWLEDGE")).as(stageSummary(book, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        }
        return signature(books);
    }

    /** The books linked one at a time, in the order of the list, each after the one before it is done. */
    private Set<String> linkOneByOne(List<UUID> books) {
        jdbc.update("UPDATE processing_job SET status = 'PENDING', attempts = 0, run_after = now() + interval '1 day'"
                + " WHERE stage = 'LINK_KNOWLEDGE'");
        for (UUID book : books) {
            jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND stage = 'LINK_KNOWLEDGE'",
                    book);
            engine.runUntilIdle();
            assertThat(stageStatus(book, "LINK_KNOWLEDGE")).as(stageSummary(book, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        }
        return signature(books);
    }

    /** What the graph says: the concepts, the aliases, and what each name of each book became and how. */
    private Set<String> signature(List<UUID> books) {
        Set<String> signature = new TreeSet<>();
        jdbc.queryForList("SELECT normalized_name FROM concept").forEach(r -> signature.add("concept|"
                + r.get("normalized_name")));
        jdbc.queryForList("SELECT a.normalized_alias, c.normalized_name FROM concept_alias a JOIN concept c ON c.id ="
                + " a.concept_id").forEach(r -> signature.add("alias|" + r.get("normalized_alias") + "|"
                        + r.get("normalized_name")));
        for (int i = 0; i < books.size(); i++) {
            int book = i;
            jdbc.queryForList("SELECT l.normalized_name, l.how, c.normalized_name AS concept FROM book_concept_link l"
                    + " JOIN concept c ON c.id = l.concept_id WHERE l.book_id = ?", books.get(i)).forEach(r ->
                    signature.add("book" + book + "|" + r.get("normalized_name") + "|" + r.get("how") + "|"
                            + r.get("concept")));
            jdbc.queryForList("SELECT c.normalized_name, count(*) AS n FROM concept_mention m JOIN concept c ON c.id ="
                    + " m.concept_id WHERE m.book_id = ? GROUP BY c.normalized_name", books.get(i)).forEach(r ->
                    signature.add("mentions" + book + "|" + r.get("normalized_name") + "|" + r.get("n")));
        }
        return signature;
    }
}
