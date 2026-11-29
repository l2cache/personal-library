package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.personallibrary.TestPdfFactory;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageCancelledException;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The lease fence: an execution that lost its job (lease expired and another worker took over) can neither write stage
 * output nor change the job, and is told to stop. Uses a lease of 3 s so the heartbeat (every second) is observable.
 */
@Import(StageFencingIT.Stages.class)
@TestPropertySource(properties = "personal-library.processing.lease=3s")
class StageFencingIT extends AbstractPipelineIT {

    static final StageKey FENCE = new StageKey("FENCE_TEST");
    static final StageKey TEXT_USER = new StageKey("TEXT_USER_TEST");

    /** A stage whose behaviour each test sets. */
    static class ScriptedStage implements Stage {
        final StageKey key;
        final boolean needsText;
        volatile Function<StageContext, StageOutcome> script = ctx -> StageOutcome.done("default");
        final AtomicInteger invocations = new AtomicInteger();

        ScriptedStage(StageKey key, boolean needsText) {
            this.key = key;
            this.needsText = needsText;
        }

        @Override
        public StageKey key() {
            return key;
        }

        @Override
        public Set<StageKey> after() {
            return needsText ? Set.of(StageKey.EXTRACT_TEXT) : Set.of();
        }

        @Override
        public boolean requiresTextLayer() {
            return needsText;
        }

        @Override
        public StageOutcome runOnline(StageContext context) {
            invocations.incrementAndGet();
            return script.apply(context);
        }
    }

    @TestConfiguration
    static class Stages {
        @Bean
        ScriptedStage fenceStage() {
            return new ScriptedStage(FENCE, false);
        }

        @Bean
        ScriptedStage textUserStage() {
            return new ScriptedStage(TEXT_USER, true);
        }

        @Bean
        @Primary
        FaultyJobs faultyJobs(JdbcClient jdbc) {
            return new FaultyJobs(jdbc);
        }
    }

    /**
     * The job repository with a switch for the heartbeat. A switch instead of a Mockito stubbing: stubbing a spy that
     * other threads (heartbeats of earlier tests) call at the same moment throws UnfinishedStubbingException.
     */
    static class FaultyJobs extends JobRepository {
        static volatile Runnable fault; // static: the bean is a proxy, a field set on it would not reach the target
        static final AtomicInteger heartbeats = new AtomicInteger();

        FaultyJobs(JdbcClient jdbc) {
            super(jdbc);
        }

        @Override
        boolean heartbeat(ClaimedJob job, Duration lease) {
            Runnable injected = fault;
            if (injected != null) {
                heartbeats.incrementAndGet();
                injected.run();
            }
            return super.heartbeat(job, lease);
        }
    }

    @Autowired
    ScriptedStage fenceStage;
    @Autowired
    ScriptedStage textUserStage;
    @Autowired
    FaultyJobs jobs;
    @MockitoSpyBean
    PdfTextExtractor extractor;
    @Autowired
    ProcessingProperties properties;

    private final ExecutorService pool = Executors.newCachedThreadPool();

    @BeforeEach
    void isolate() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS fence_test_output (book_id uuid, step text)");
        jdbc.update("DELETE FROM fence_test_output");
        FaultyJobs.fault = null;
        fenceStage.invocations.set(0);
        fenceStage.script = ctx -> StageOutcome.done("default");
        textUserStage.script = ctx -> StageOutcome.done("default");
        engine.resume();
    }

    /** Uploads a book and leaves only {@code keep} pending. */
    private UUID bookWithOnly(StageKey keep, byte[] pdf) throws Exception {
        UUID id = upload(pdf);
        jdbc.update("UPDATE processing_job SET status = 'DONE' WHERE book_id = ? AND stage <> ?", id, keep.value());
        return id;
    }

    private void write(org.springframework.jdbc.core.JdbcTemplate t, UUID book, String step) {
        t.update("INSERT INTO fence_test_output (book_id, step) VALUES (?, ?)", book, step);
    }

    private List<String> output(UUID book) {
        return jdbc.queryForList("SELECT step FROM fence_test_output WHERE book_id = ? ORDER BY step", String.class,
                book);
    }

    private Boolean runOne(String owner, UUID book) {
        return engine.runOne(owner, bookId(book));
    }

    /** Expires the lease of the job and lets {@code owner} take it over, retrying while a heartbeat renews it. */
    private void takeOver(UUID book, StageKey stage, String owner) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until(() -> {
            jdbc.update("UPDATE processing_job SET lease_until = now() - interval '1 second' "
                    + "WHERE book_id = ? AND stage = ? AND status = 'RUNNING'", book, stage.value());
            return runOne(owner, book);
        });
    }

    @Test
    void ofTwoCompetingWorkersExactlyOneRunsTheStage() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("compete-" + System.nanoTime(), 3, 0));
        fenceStage.script = ctx -> {
            sleep(400);
            return ctx.complete(t -> {
                write(t, id, "done");
                return StageOutcome.done("ran");
            });
        };
        CountDownLatch start = new CountDownLatch(1);
        List<java.util.concurrent.Future<Boolean>> workers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String owner = engine.newOwner("competitor-" + i);
            workers.add(pool.submit(() -> {
                start.await();
                return runOne(owner, id);
            }));
        }
        start.countDown();
        int ran = 0;
        for (var worker : workers) {
            ran += worker.get(20, TimeUnit.SECONDS) ? 1 : 0;
        }

        assertThat(ran).isEqualTo(1);
        assertThat(fenceStage.invocations.get()).isEqualTo(1);
        assertThat(output(id)).containsExactly("done");
        assertThat(jobStatuses(id)).containsEntry("FENCE_TEST", "DONE");
    }

    @Test
    void aStaleWorkersOutputIsRejectedAndItsAttemptIsNotConsumed() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("stale-" + System.nanoTime(), 3, 0));
        CountDownLatch firstWrote = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        AtomicReference<Throwable> staleResult = new AtomicReference<>();
        fenceStage.script = ctx -> {
            if (fenceStage.invocations.get() == 1) {
                ctx.fenced(t -> {
                    write(t, id, "first-A");
                    return null;
                });
                firstWrote.countDown();
                await(goOn);
                try {
                    ctx.fenced(t -> {
                        write(t, id, "first-B");
                        return null;
                    });
                    return ctx.complete(t -> {
                        write(t, id, "first-done");
                        return StageOutcome.done("stale");
                    });
                } catch (RuntimeException e) {
                    staleResult.set(e);
                    throw e;
                }
            }
            return ctx.complete(t -> {
                write(t, id, "second-done");
                return StageOutcome.done("takeover");
            });
        };
        var first = pool.submit(() -> runOne("worker-1", id));
        assertThat(firstWrote.await(20, TimeUnit.SECONDS)).isTrue();

        takeOver(id, FENCE, "worker-2");
        goOn.countDown();
        first.get(20, TimeUnit.SECONDS);

        assertThat(staleResult.get()).isInstanceOf(StageCancelledException.class);
        assertThat(((StageCancelledException) staleResult.get()).reason())
                .isEqualTo(StageCancelledException.Reason.LEASE_LOST);
        assertThat(output(id)).containsExactly("first-A", "second-done");
        assertThat(jdbc.queryForMap("SELECT status, attempts, claims, reclaims, summary FROM processing_job "
                + "WHERE book_id = ? AND stage = 'FENCE_TEST'", id)).containsEntry("status", "DONE")
                .containsEntry("attempts", 0).containsEntry("claims", 2).containsEntry("reclaims", 1)
                .containsEntry("summary", "takeover");
    }

    @Test
    void theHeartbeatNoticesTheTakeoverAndCancelsTheRunningStage() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("cancel-" + System.nanoTime(), 3, 0));
        CountDownLatch running = new CountDownLatch(1);
        AtomicReference<StageCancelledException.Reason> seen = new AtomicReference<>();
        fenceStage.script = ctx -> {
            if (fenceStage.invocations.get() == 1) {
                running.countDown();
                try {
                    for (int i = 0; i < 400; i++) {
                        ctx.checkActive();
                        sleep(50);
                    }
                } catch (StageCancelledException e) {
                    seen.set(e.reason());
                    throw e;
                }
                return StageOutcome.done("not cancelled");
            }
            return StageOutcome.done("second");
        };
        var first = pool.submit(() -> runOne("worker-1", id));
        assertThat(running.await(20, TimeUnit.SECONDS)).isTrue();

        takeOver(id, FENCE, "worker-2");
        first.get(15, TimeUnit.SECONDS);

        assertThat(seen.get()).isEqualTo(StageCancelledException.Reason.LEASE_LOST);
        assertThat(jdbc.queryForMap("SELECT status, attempts, summary FROM processing_job WHERE book_id = ? "
                + "AND stage = 'FENCE_TEST'", id)).containsEntry("status", "DONE").containsEntry("attempts", 0)
                .containsEntry("summary", "second");
    }

    @Test
    void aHeartbeatThatFailsTransientlyIsRetriedAndTheRunKeepsItsLease() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("transient-" + System.nanoTime(), 3, 0));
        AtomicInteger failures = new AtomicInteger();
        FaultyJobs.fault = () -> {
            if (failures.incrementAndGet() <= 3) {
                throw new DataAccessResourceFailureException("injected connection failure");
            }
        };
        CountDownLatch finish = new CountDownLatch(1);
        fenceStage.script = ctx -> {
            // runs until the test has looked at the lease: the length of the run is not a guess of the test
            try {
                while (!finish.await(50, TimeUnit.MILLISECONDS)) {
                    ctx.checkActive();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return ctx.complete(t -> {
                write(t, id, "finished");
                return StageOutcome.done("kept the lease");
            });
        };
        var first = pool.submit(() -> runOne("worker-1", id));
        // three heartbeats fail, the fourth renews, two more follow: the run is by now older than the lease (3 s) and
        // lives on only because the renewals went through
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> failures.get() >= 6);

        assertThat(runOne("worker-2", id)).as("the lease is still valid, nobody may take the job over").isFalse();
        finish.countDown();
        first.get(20, TimeUnit.SECONDS);

        assertThat(failures.get()).isGreaterThan(3);
        assertThat(output(id)).containsExactly("finished");
        assertThat(jdbc.queryForMap("SELECT status, attempts, reclaims FROM processing_job WHERE book_id = ? "
                + "AND stage = 'FENCE_TEST'", id)).containsEntry("status", "DONE").containsEntry("attempts", 0)
                .containsEntry("reclaims", 0);
    }

    @Test
    void aHeartbeatThatNeverSucceedsCancelsTheStageBeforeAnotherWorkerCouldTakeOver() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("dead-heartbeat-" + System.nanoTime(), 3, 0));
        FaultyJobs.fault = () -> {
            throw new DataAccessResourceFailureException("injected connection failure");
        };
        AtomicReference<StageCancelledException.Reason> seen = new AtomicReference<>();
        fenceStage.script = ctx -> {
            try {
                for (int i = 0; i < 400; i++) {
                    ctx.checkActive();
                    sleep(50);
                }
            } catch (StageCancelledException e) {
                seen.set(e.reason());
                throw e;
            }
            return StageOutcome.done("not cancelled");
        };
        long started = System.nanoTime();

        runOne("worker-1", id);

        assertThat(seen.get()).isEqualTo(StageCancelledException.Reason.LEASE_LOST);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        // lost leases are not failures: the job is still RUNNING (expired) and counts no attempt
        assertThat(jdbc.queryForMap("SELECT status, attempts FROM processing_job WHERE book_id = ? "
                + "AND stage = 'FENCE_TEST'", id)).containsEntry("status", "RUNNING").containsEntry("attempts", 0);
        FaultyJobs.fault = null;
    }

    @Test
    void aShutdownGivesTheJobBackWithoutCountingAFailure() throws Exception {
        UUID id = bookWithOnly(FENCE, TestBooks.numbered("shutdown-" + System.nanoTime(), 3, 0));
        CountDownLatch running = new CountDownLatch(1);
        fenceStage.script = ctx -> {
            running.countDown();
            for (int i = 0; i < 400; i++) {
                ctx.checkActive();
                sleep(50);
            }
            return StageOutcome.done("not stopped");
        };
        var first = pool.submit(() -> runOne("worker-1", id));
        assertThat(running.await(20, TimeUnit.SECONDS)).isTrue();

        engine.beginShutdown();
        first.get(10, TimeUnit.SECONDS);

        assertThat(jdbc.queryForMap("SELECT status, attempts, lease_owner, run_after <= now() AS due "
                + "FROM processing_job WHERE book_id = ? AND stage = 'FENCE_TEST'", id))
                .containsEntry("status", "PENDING").containsEntry("attempts", 0).containsEntry("lease_owner", null)
                .containsEntry("due", true);
        engine.resume();
        fenceStage.script = ctx -> StageOutcome.done("after restart");
        assertThat(runOne("worker-2", id)).isTrue();
        assertThat(jobStatuses(id)).containsEntry("FENCE_TEST", "DONE");
    }

    @Test
    void aStageThatNeedsTheTextIsSkippedWithAReasonForAScan() throws Exception {
        UUID id = upload(TestPdfFactory.scanned("scan-skip-" + System.nanoTime(), "A Scan", "Some Author"));
        jdbc.update("UPDATE processing_job SET status = 'SKIPPED' WHERE book_id = ? AND stage = 'FENCE_TEST'", id);

        engine.runUntilIdle(bookId(id));

        assertThat(indexingStatus(id)).isEqualTo("NO_TEXT_LAYER");
        assertThat(jobStatuses(id)).containsEntry("TEXT_USER_TEST", "SKIPPED").containsEntry("EXTRACT_TEXT", "DONE")
                .containsEntry("PAGE_LABELS", "DONE").containsEntry("TOC_LOCATE", "DONE");
        assertThat(jdbc.queryForObject("SELECT summary FROM processing_job WHERE book_id = ? AND stage = "
                + "'TEXT_USER_TEST'", String.class, id)).contains("no text layer");
        assertThat(textUserStage.invocations.get()).isZero();
    }

    @Test
    void aScanIsNotSettledWhileItsLaterStagesArePending() throws Exception {
        UUID id = upload(TestPdfFactory.scanned("scan-pending-" + System.nanoTime(), "A Scan", "Some Author"));
        jdbc.update("UPDATE processing_job SET status = 'SKIPPED' WHERE book_id = ? AND stage IN ('FENCE_TEST', 'SECTION_MAP', 'TOC_PARSE', "
                + "'TEXT_USER_TEST')", id);
        jdbc.update("UPDATE processing_job SET status = 'DONE' WHERE book_id = ? AND stage IN ('COVER', "
                + "'EXTRACT_TEXT')", id);
        jdbc.update("""
                INSERT INTO book_text (book_id, generation, extractor_version, page_count, char_count, text_pages,
                                       failed_pages, has_text_layer)
                VALUES (?, 1, 'test', 1, 0, 0, 0, false)""", id);

        engine.refresh(bookId(id));

        assertThat(indexingStatus(id)).isEqualTo("RUNNING");
        engine.runUntilIdle(bookId(id));
        assertThat(indexingStatus(id)).isEqualTo("NO_TEXT_LAYER");
    }

    @Test
    void extractionThatLosesItsLeaseHalfWayWritesNothingMoreAndTheTakeoverIsComplete() throws Exception {
        UUID id = bookWithOnly(StageKey.EXTRACT_TEXT, TestBooks.numbered("extract-lease-" + System.nanoTime(), 60, 0));
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (first.getAndSet(false)) {
                Object[] args = invocation.getArguments();
                PdfTextExtractor.PageSink real = (PdfTextExtractor.PageSink) args[2];
                args[2] = (PdfTextExtractor.PageSink) page -> {
                    real.accept(page);
                    if (page.pageNo() == 30) { // one batch of 25 pages is committed, the next is open
                        reached.countDown();
                        await(goOn);
                    }
                };
            }
            return invocation.callRealMethod();
        }).when(extractor).extract(any(), any(), any());
        var stale = pool.submit(() -> runOne("worker-1", id));
        assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_page WHERE book_id = ?", Integer.class, id))
                .isEqualTo(25);

        takeOver(id, StageKey.EXTRACT_TEXT, "worker-2");
        goOn.countDown();
        stale.get(30, TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_page WHERE book_id = ?", Integer.class, id))
                .as("the stale run's pages are gone and it wrote no more").isEqualTo(60);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT generation) FROM book_page WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT status, attempts, reclaims, error FROM processing_job WHERE book_id = ? "
                + "AND stage = 'EXTRACT_TEXT'", id)).containsEntry("status", "DONE").containsEntry("attempts", 0)
                .containsEntry("reclaims", 1).containsEntry("error", null);
        assertThat(jdbc.queryForObject("SELECT page_count FROM book_text WHERE book_id = ?", Integer.class, id))
                .isEqualTo(60);
    }

    @Test
    void anExtractionThatFailsHalfWayLeavesTheOldTextActive() throws Exception {
        UUID id = bookWithOnly(StageKey.EXTRACT_TEXT, TestBooks.numbered("old-text-" + System.nanoTime(), 40, 0));
        assertThat(runOne("worker-1", id)).isTrue();
        long oldGeneration = jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id);
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now(), attempts = 0 "
                + "WHERE book_id = ? AND stage = 'EXTRACT_TEXT'", id);
        AtomicBoolean fail = new AtomicBoolean(true);
        doAnswer(invocation -> {
            Object[] args = invocation.getArguments();
            PdfTextExtractor.PageSink real = (PdfTextExtractor.PageSink) args[2];
            args[2] = (PdfTextExtractor.PageSink) page -> {
                real.accept(page);
                if (fail.get() && page.pageNo() == 30) {
                    throw new java.io.IOException("disk gone");
                }
            };
            return invocation.callRealMethod();
        }).when(extractor).extract(any(), any(), any());

        runOne("worker-2", id);

        // readers still see the complete old text; the half-written generation is not visible
        assertThat(jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id))
                .isEqualTo(oldGeneration);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_page_active WHERE book_id = ?", Integer.class, id))
                .isEqualTo(40);
        assertThat(jobStatuses(id)).containsEntry("EXTRACT_TEXT", "PENDING");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = "
                + "'EXTRACT_TEXT'", Integer.class, id)).isEqualTo(1);

        fail.set(false);
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND stage = 'EXTRACT_TEXT'", id);
        assertThat(runOne("worker-3", id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_page WHERE book_id = ?", Integer.class, id))
                .as("the leftovers of the failed run are removed").isEqualTo(40);
        assertThat(jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id))
                .isGreaterThan(oldGeneration);
    }

    @Test
    void extractionFailsWhenThePdfIsGoneInsteadOfStoringEmptyPages() throws Exception {
        UUID id = bookWithOnly(StageKey.EXTRACT_TEXT, TestBooks.numbered("io-" + System.nanoTime(), 40, 0));
        doAnswer(invocation -> {
            throw new java.nio.channels.ClosedChannelException();
        }).when(extractor).extract(any(), any(), any());

        runOne("worker-1", id);

        assertThat(jobStatuses(id)).containsEntry("EXTRACT_TEXT", "PENDING");
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = "
                + "'EXTRACT_TEXT'", String.class, id)).contains("ClosedChannelException");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_text WHERE book_id = ?", Integer.class, id))
                .isZero();
        assertThat(Set.copyOf(jdbc.queryForList("SELECT count(*) FROM book_page WHERE book_id = ?", Integer.class,
                id))).containsExactly(0);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
