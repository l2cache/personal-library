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
import java.util.concurrent.atomic.AtomicBoolean;

import com.personallibrary.retrieval.RetrievalLibrary;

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
                .allMatch(s -> s.matches("(?s).*commit \\d+ ms under the lock.*"));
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

    @Test
    void aMergeTargetThatIsGoneBeforeTheCommitIsDecidedAgain() throws Exception {
        knowledge.sameAs.put("constructors", "Builders");
        String suffix = Long.toString(System.nanoTime());
        book("Gone A " + suffix, null, chapter("A", prose(900, "builders")));
        engine.runUntilIdle();
        UUID second = book("Gone B " + suffix, null, chapter("B", prose(900, "constructors")));
        AtomicBoolean deleted = new AtomicBoolean();
        // the concept the second book was merged into is deleted (its only book was) after the book decided
        stage.beforeCommit = book -> {
            if (book.equals(second) && deleted.compareAndSet(false, true)) {
                jdbc.update("DELETE FROM concept WHERE normalized_name = 'builders'");
            }
        };

        engine.runUntilIdle();

        assertThat(deleted).isTrue();
        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(stageSummary(second, "LINK_KNOWLEDGE")).contains("decided again at the commit");
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", String.class, second)).isEqualTo("NEW");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM concept_mention m JOIN concept c ON c.id = m.concept_id WHERE"
                + " c.normalized_name = 'constructors' AND m.book_id = ?", second)).isPositive();
    }

    @Test
    void aLinkOfAnEarlierRunThatIsRemovedOrMovedBeforeTheCommitIsDecidedAgainOrFollowed() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        UUID book = book("Reused " + suffix, null, chapter("R", prose(900, "gardening")));
        engine.runUntilIdle();
        UUID gardening = jdbc.queryForObject("SELECT id FROM concept WHERE normalized_name = 'gardening'", UUID.class);

        // removed: the name is the concept of that name, without a question
        start(book);
        AtomicBoolean removed = new AtomicBoolean();
        stage.beforeCommit = b -> {
            if (b.equals(book) && removed.compareAndSet(false, true)) {
                jdbc.update("DELETE FROM book_concept_link WHERE book_id = ?", book);
            }
        };
        engine.runUntilIdle();
        assertThat(removed).isTrue();
        assertThat(stageSummary(book, "LINK_KNOWLEDGE")).contains("1 names decided again at the commit");
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'gardening'", String.class, book)).isEqualTo("EXACT");

        // moved: another book's decision made the name another concept; the mentions follow the link
        UUID moved = UUID.randomUUID();
        jdbc.update("INSERT INTO concept (id, name, normalized_name) VALUES (?, 'Moved', 'moved')", moved);
        start(book);
        AtomicBoolean done = new AtomicBoolean();
        stage.beforeCommit = b -> {
            if (b.equals(book) && done.compareAndSet(false, true)) {
                jdbc.update("UPDATE book_concept_link SET concept_id = ? WHERE book_id = ?", moved, book);
            }
        };
        engine.runUntilIdle();
        assertThat(done).isTrue();
        assertThat(stageSummary(book, "LINK_KNOWLEDGE")).doesNotContain("decided again");
        assertThat(jdbc.queryForObject("SELECT concept_id FROM book_concept_link WHERE book_id = ? AND normalized_name"
                + " = 'gardening'", UUID.class, book)).isEqualTo(moved);
        assertThat(count("SELECT count(*) FROM concept_mention WHERE book_id = ? AND concept_id = ?", book, moved))
                .isPositive();
        assertThat(count("SELECT count(*) FROM concept_mention WHERE book_id = ? AND concept_id = ?", book, gardening))
                .isZero();
    }

    @Test
    void aNameMergedIntoAConceptOfItsBookFollowsWhenThatConceptTurnsOutToExist() throws Exception {
        knowledge.sameAs.put("constructors", "Builders");
        String suffix = Long.toString(System.nanoTime());
        // P names "Builders"; Q names it too, and a name of a later group that is "Builders": merged into the concept Q
        // would make, which is the library's after P commits
        List<UUID> books = new ArrayList<>();
        books.add(book("Dependent P " + suffix, null, chapter("P", prose(900, "builders"))));
        books.add(book("Dependent Q " + suffix, null, manyNames("constructors")));
        holdLink(books);
        engine.runUntilIdle();
        Set<String> together = linkTogether(books, true);

        assertThat(stageSummary(books.get(1), "LINK_KNOWLEDGE")).contains("decided again at the commit");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isZero();
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'builders'", String.class, books.get(1))).isEqualTo("EXACT");
        jdbc.update("DELETE FROM concept");
        properties.setLinkConcurrency(1);
        stage.beforeCommit = null;
        stage.afterCommit = null;
        assertThat(together).isEqualTo(linkOneByOne(books));
    }

    @Test
    void aNameThatBecomesANewConceptOfItsBookIsWhatALaterNameIsMergedInto() throws Exception {
        knowledge.sameAs.put("builders", "Receivers");
        knowledge.sameAs.put("constructors", "Builders");
        String suffix = Long.toString(System.nanoTime());
        book("Made P " + suffix, null, chapter("P", prose(900, "receivers")));
        engine.runUntilIdle();
        UUID second = book("Made Q " + suffix, null, manyNames("constructors"));
        AtomicBoolean deleted = new AtomicBoolean();
        // "Builders" was merged into "Receivers", which is gone at the commit: it is a concept of its own now, and the
        // later "Constructors" (decided as new without it) is the same as it
        stage.beforeCommit = book -> {
            if (book.equals(second) && deleted.compareAndSet(false, true)) {
                jdbc.update("DELETE FROM concept WHERE normalized_name = 'receivers'");
            }
        };

        engine.runUntilIdle();

        assertThat(deleted).isTrue();
        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'builders'", String.class, second)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", String.class, second)).isEqualTo("MERGED");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isZero();
        assertThat(count("SELECT count(*) FROM concept_alias a JOIN concept c ON c.id = a.concept_id WHERE"
                + " a.normalized_alias = 'constructors' AND c.normalized_name = 'builders'")).isEqualTo(1);
    }

    private static final String[] FILLERS = {"quillwort", "nebulous", "marzipan", "tarragon", "windmill", "porcelain",
        "saxophone", "trombone", "labyrinth", "kangaroo", "dandelion"};

    /**
     * A book of thirteen names, "builders" in every part (so the first), the fillers once each and {@code last} the last:
     * more names than one group of the decision holds.
     */
    private static RetrievalLibrary.Sec[] manyNames(String last) {
        List<RetrievalLibrary.Sec> chapters = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            chapters.add(chapter("N" + i, prose(7600, "builders", FILLERS[2 * i], FILLERS[2 * i + 1])));
        }
        chapters.add(chapter("N5", prose(7600, "builders", FILLERS[10], last)));
        return chapters.toArray(new RetrievalLibrary.Sec[0]);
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
