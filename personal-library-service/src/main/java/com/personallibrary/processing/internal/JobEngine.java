package com.personallibrary.processing.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TraceContext;
import com.personallibrary.processing.ProcessingView;
import com.personallibrary.processing.ProcessingView.BatchView;
import com.personallibrary.processing.ProcessingView.StageView;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageCancelledException;
import com.personallibrary.processing.StageCancelledException.Reason;
import com.personallibrary.processing.StageFatalException;
import com.personallibrary.processing.StageBusyException;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.internal.JobRepository.ClaimedJob;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.personallibrary.shared.SafeText;

/**
 * Runs the stage jobs: claims the next due job whose predecessors finished, executes its stage with a lease that a
 * heartbeat keeps alive, records the outcome and keeps {@code Book.indexingStatus} in step with the job states.
 *
 * <p><b>Fencing.</b> An execution is identified by {@code (owner, claims)}. Every state change of the job and every
 * output transaction of the stage (through {@link StageContext#fenced} and {@link StageContext#complete}) verifies that
 * identity under a row lock, so an execution whose lease was taken over can neither write output nor change the job.
 * It is also cancelled: the heartbeat that notices the loss (or cannot renew the lease before it expires) flags the
 * run, and the stage's next {@link StageContext#checkActive()} throws.
 *
 * <p><b>Attempts.</b> Only an exception from the stage counts as a failed attempt. A takeover of an expired lease and a
 * shutdown do not; a job that keeps losing its worker ends {@code FAILED} after {@code max-reclaims} takeovers.
 */
@Component
public class JobEngine {

    private static final Logger log = LoggerFactory.getLogger(JobEngine.class);

    private final JobRepository jobs;
    private final StageRegistry registry;
    private final ProcessingProperties properties;
    private final BookService books;
    private final IndexingProgress progress;
    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final BatchGateway batches;
    private final TransactionTemplate transaction;
    private final String defaultOwner = "engine-" + UUID.randomUUID();
    private volatile boolean stopping;

    JobEngine(JobRepository jobs, StageRegistry registry, ProcessingProperties properties, BookService books,
            IndexingProgress progress, JdbcClient jdbc, JdbcTemplate template,
            BatchGateway batches, PlatformTransactionManager transactionManager) {
        this.jobs = jobs;
        this.registry = registry;
        this.properties = properties;
        this.books = books;
        this.progress = progress;
        this.jdbc = jdbc;
        this.template = template;
        this.batches = batches;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** The owner id of a new worker thread; every thread has its own, so no two executions share a fence. */
    String newOwner(String name) {
        return defaultOwner + "/" + name;
    }

    /** Creates the jobs of every registered stage the book lacks and refreshes its status. Idempotent. */
    public void enqueue(BookId bookId, IndexingMode mode) {
        if (jobs.ensureJobs(bookId, mode, versions()) > 0) {
            log.info("Queued {} processing stage(s) for book {}", registry.order().size(), bookId);
        }
        requeueOutdated(bookId);
        refresh(bookId);
    }

    /** The current code version of every registered stage, in pipeline order. */
    private Map<StageKey, Integer> versions() {
        Map<StageKey, Integer> result = new LinkedHashMap<>();
        registry.order().forEach(key -> result.put(key, registry.version(key)));
        return result;
    }

    /**
     * Queues again the stages whose job last ran with an older {@link Stage#version()} than the code now has, with
     * every stage behind them: a change of what a stage produces reaches the books processed earlier. A job records
     * the version when it is claimed, so a stage that failed or was blocked at the current version is not queued
     * again here (the retry endpoint does that).
     */
    private void requeueOutdated(BookId bookId) {
        Set<StageKey> outdated = new LinkedHashSet<>();
        for (var finished : jobs.finished(bookId)) {
            if (registry.contains(finished.stage()) && (finished.stageVersion() < registry.version(finished.stage())
                    || isOutdated(finished, bookId))) {
                outdated.add(finished.stage());
                if (finished.stageVersion() < registry.version(finished.stage())
                        || registry.get(finished.stage()).outdatedInvalidatesDependents()) {
                    outdated.addAll(registry.dependents(finished.stage()));
                }
            }
        }
        if (!outdated.isEmpty()) {
            int queued = jobs.requeue(bookId, outdated);
            log.info("Stage(s) {} of book {} changed since they ran; {} job(s) queued again", outdated, bookId, queued);
        }
    }

    /** A finished (not failed) job whose stage says that its output no longer fits the book. */
    private boolean isOutdated(JobRepository.Finished finished, BookId bookId) {
        if (!"DONE".equals(finished.status()) && !"SKIPPED".equals(finished.status())) {
            return false;
        }
        try {
            return registry.get(finished.stage()).outdated(bookId);
        } catch (RuntimeException e) {
            log.warn("Could not tell whether stage {} of book {} is outdated: {}", finished.stage(), bookId,
                    e.toString());
            return false;
        }
    }

    /**
     * Puts the failed stages of a book (and the ones blocked behind them) and the ones that ended degraded back in the
     * queue. Returns how many. The stages that worked around a failed or degraded one run again when it completes
     * ({@link #settle}).
     */
    public int retryFailed(BookId bookId) {
        // The stages behind a degraded one finished on its fallback result: they wait for it again, as the stages
        // behind a failed one (blocked) do.
        Set<StageKey> behindDegraded = new LinkedHashSet<>();
        jobs.finished(bookId).stream().filter(f -> f.degradedReason() != null && registry.contains(f.stage()))
                .forEach(f -> behindDegraded.addAll(registry.dependents(f.stage())));
        int count = jobs.retryFailed(bookId);
        jobs.requeue(bookId, behindDegraded);
        refresh(bookId);
        return count;
    }

    /**
     * Queues a finished stage again on the owner's request ({@code forgetAnswers}: also drops the model answers the
     * stage stored, so that it asks the models again instead of reusing them). A stage that is running or waiting
     * is left alone. Returns how many jobs were queued (0 or 1).
     */
    public int rerun(BookId bookId, StageKey stage, boolean forgetAnswers) {
        return rerun(bookId, stage, forgetAnswers, Set.of());
    }

    /** As {@link #rerun(BookId, StageKey, boolean)}; the stored answers of the {@code keep} purposes are not forgotten. */
    public int rerun(BookId bookId, StageKey stage, boolean forgetAnswers, Set<String> keep) {
        if (!registry.contains(stage)) {
            throw new IllegalArgumentException("No stage " + stage);
        }
        int queued = transaction.execute(tx -> {
            int count = jobs.requeue(bookId, Set.of(stage));
            if (count > 0 && forgetAnswers) {
                StageMemo.clearExcept(template, bookId, stage, keep);
            }
            return count;
        });
        refresh(bookId);
        return queued;
    }

    public ProcessingView view(BookId bookId) {
        var book = books.get(bookId).book();
        List<StageView> stages = jobs.rows(bookId).stream()
                .filter(row -> registry.contains(row.stage()))
                .sorted(Comparator.comparingInt(row -> registry.order().indexOf(row.stage())))
                .map(row -> new StageView(row.stage(), registry.allPredecessors(row.stage()), row.status(), row.attempts(),
                        row.startedAt(), row.finishedAt(), row.summary(), row.error(), row.degradedReason(),
                        batchView(bookId, row), registry.get(row.stage()).enrichment(),
                        "PENDING".equals(row.status()) && registry.get(row.stage()).proceedsWhileOwnerDecides()
                                && jobs.waitsForOwner(bookId, row.stage())))
                .toList();
        return new ProcessingView(book.indexingStatus(), book.indexingMode(), stages);
    }

    /** What the owner sees of the batches a stage waits for; null when the stage has none pending. */
    private BatchView batchView(BookId bookId, JobRepository.JobRow row) {
        if ("BATCH_INCOMPLETE".equals(row.status())) {
            return batches.tally(bookId.value(), row.stage().value())
                    .map(t -> new BatchView(t.vendor(), null, null, 0, t.requests(), t.answered(), 0, null))
                    .orElse(null);
        }
        if (!"AWAITING_BATCH".equals(row.status())) {
            return null;
        }
        return batches.progress(bookId.value(), row.stage().value())
                .map(p -> new BatchView(p.vendor(), p.submittedAt(), p.expiresAt(), p.batches(), p.requests(), p.done(),
                        p.failed(), p.detail()))
                .orElse(null);
    }

    /**
     * Changes how the book is indexed from now on. In {@code SYNC} mode the stages that wait for a vendor batch are
     * released: the outstanding batches are given up (what has ended meanwhile is kept) and the stage finishes the rest
     * with online calls, reusing every answer already stored. In {@code BATCH} mode the stages that start from now on
     * use batches; a stage that is running finishes as it began.
     */
    public void switchMode(BookId bookId, IndexingMode mode) {
        progress.setIndexingMode(bookId, mode);
        jobs.setMode(bookId, mode);
        if (mode == IndexingMode.SYNC) {
            int released = jobs.wakeIncomplete(bookId);
            if (released > 0) {
                log.info("Book {} switched to synchronous indexing: {} stage(s) that waited for the owner continue",
                        bookId, released);
            }
            int cancelled = batches.abandonBook(bookId.value());
            for (var waiting : jobs.awaitingBatch()) {
                if (waiting.bookId().equals(bookId)) {
                    jobs.wake(bookId, waiting.stage());
                    log.info("Book {} switched to synchronous indexing: stage {} stops waiting", bookId,
                            waiting.stage());
                }
            }
            if (cancelled > 0) {
                log.info("Book {} switched to synchronous indexing: {} outstanding batch(es) given up", bookId,
                        cancelled);
            }
        }
        refresh(bookId);
    }

    /**
     * Wakes the jobs whose batches have all ended (or were never confirmed and are gone): they go back to the queue
     * and apply the results. Cheap; called before every claim and by the tests.
     */
    void wakeSettledBatches() {
        var awaiting = jobs.awaitingBatch();
        if (awaiting.isEmpty()) {
            return;
        }
        var ready = batches.withoutUnsettled(awaiting.stream()
                .map(a -> new BatchGateway.StageRef(a.bookId().value(), a.stage().value())).toList());
        for (var stage : ready) {
            BookId book = new BookId(stage.bookId());
            if (jobs.wake(book, new StageKey(stage.stage())) > 0) {
                log.info("Batch work of stage {} of book {} has ended; the stage runs again", stage.stage(), book);
                refresh(book);
            }
        }
    }

    /** Tells running executions that the application is stopping; they give their job back at their next check. */
    void beginShutdown() {
        stopping = true;
    }

    /** Lets executions run again after {@link #beginShutdown()} (the workers were started again). */
    void resume() {
        stopping = false;
    }

    private final java.util.List<Runnable> embedListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.List<Runnable> idleListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Runs {@code listener} after every {@code EMBED} job this engine ran (finished, failed or waiting). */
    void onEmbedJob(Runnable listener) {
        embedListeners.add(listener);
    }

    /** Runs {@code listener} whenever a worker finds no job due (about once per poll interval per worker). */
    void onIdle(Runnable listener) {
        idleListeners.add(listener);
    }

    /** Called by a worker that found nothing to do. */
    void idle() {
        notifyAll(idleListeners);
    }

    private static void notifyAll(java.util.List<Runnable> listeners) {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                log.warn("A listener of the job engine failed: {}", e.toString());
            }
        }
    }

    /** The owner id {@link #runOne()} claims with. */
    String defaultOwner() {
        return defaultOwner;
    }

    /** Claims and runs one job as the default owner. Returns false when no job was due. */
    public boolean runOne() {
        return runOne(defaultOwner);
    }

    /** Claims and runs one job as {@code owner}. Returns false when no job was due. */
    boolean runOne(String owner) {
        return runOne(owner, null);
    }

    /** Claims and runs one job of {@code onlyBook} (any book when null) as {@code owner}. */
    boolean runOne(String owner, BookId onlyBook) {
        for (var abandoned : jobs.failAbandoned(properties.maxReclaims())) {
            log.warn("Stage {} of book {} is FAILED: its workers kept stopping without finishing", abandoned.stage(),
                    abandoned.bookId());
            jobs.block(abandoned.bookId(), registry.dependents(abandoned.stage()));
            refresh(abandoned.bookId());
        }
        wakeIfDue();
        var claimed = jobs.claim(owner, properties.lease(), registry.predecessors(), registry.softPredecessors(),
                registry.tolerantOfOwnerDecision(), registry.enrichmentStages(), properties.enrichmentMaxWait(),
                versions(), onlyBook);
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedJob job = claimed.get();
        refresh(job.bookId());
        execute(job);
        refresh(job.bookId());
        if (StageKey.EMBED.equals(job.stage())) {
            notifyAll(embedListeners);
        }
        return true;
    }

    private volatile long lastWake;

    /** Looks for ended batches at most once per poll interval, however many workers claim. */
    private void wakeIfDue() {
        long now = System.nanoTime();
        if (now - lastWake < properties.pollInterval().toNanos()) {
            return;
        }
        lastWake = now;
        try {
            wakeSettledBatches();
        } catch (RuntimeException e) {
            log.warn("Could not look for ended batches: {}", e.toString());
        }
    }

    /** Makes the queued job of a stage that waits for its turn due now; returns whether there was one. */
    public boolean runSoon(BookId bookId, StageKey stage) {
        return jobs.runSoon(bookId, stage) > 0;
    }

    /** Runs the jobs of one book until none is due. Returns how many ran. */
    int runUntilIdle(BookId onlyBook) {
        int ran = 0;
        wakeSettledBatches();
        while (runOne(defaultOwner, onlyBook)) {
            ran++;
        }
        return ran;
    }

    /** Runs jobs until none is due (jobs waiting for a retry delay are not due). Returns how many ran. */
    public int runUntilIdle() {
        int ran = 0;
        wakeSettledBatches();
        while (runOne()) {
            ran++;
        }
        return ran;
    }

    private void execute(ClaimedJob job) {
        Stage stage = registry.get(job.stage());
        RunContext context = new RunContext(job);
        if (stage.requiresTextLayer() && !hasTextLayer(job.bookId())) {
            if (settle(job, StageOutcome.skipped("Skipped: the PDF has no text layer"), template)) {
                log.info("Stage {} of book {} skipped: no text layer", job.stage(), job.bookId());
            }
            return;
        }
        Thread heartbeat = Thread.ofVirtual().name("job-heartbeat").start(context::heartbeatLoop);
        try {
            StageOutcome outcome = TraceContext.run(job.traceId(), () -> {
                try {
                    if (stage.supportsBatch()) {
                        return runWithBatches(job, stage, context);
                    }
                    stage.prepare(context);
                    return stage.runOnline(context);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new StageFailure(e);
                }
            });
            heartbeat.interrupt();
            if (context.completed == null) {
                if (!settle(job, outcome, template)) {
                    log.warn("Stage {} of book {} finished after its lease was taken over; the result is discarded",
                            job.stage(), job.bookId());
                }
            }
        } catch (Throwable e) {
            heartbeat.interrupt();
            Throwable cause = e instanceof StageFailure && e.getCause() != null ? e.getCause() : e;
            Reason cancelled = cancellation(cause, context);
            if (cancelled == Reason.SHUTDOWN) {
                Thread.interrupted(); // the worker is being stopped; the job goes back without a failure
                jobs.release(job);
                log.info("Stage {} of book {} was interrupted by shutdown and goes back to the queue", job.stage(),
                        job.bookId());
            } else if (cancelled == Reason.LEASE_LOST) {
                log.warn("Stage {} of book {} lost its lease to another worker; its output was not committed",
                        job.stage(), job.bookId());
            } else if (cause instanceof BatchSuspended suspended) {
                suspend(job, suspended);
            } else if (cause instanceof BatchIncomplete incomplete) {
                if (jobs.batchIncomplete(job, incomplete.getMessage())) {
                    log.warn("Stage {} of book {} waits for the owner: {}", job.stage(), job.bookId(),
                            incomplete.getMessage());
                } else {
                    jobs.release(job); // the book is synchronous now (or the lease is gone): run the stage again
                }
            } else if (cause instanceof StageBusyException busy) {
                if (jobs.busy(job, busy.getMessage(), Instant.now().plus(busy.retryAfter()))) {
                    log.debug("Stage {} of book {} gives its worker back, next try in {}: {}", job.stage(),
                            job.bookId(), busy.retryAfter(), busy.getMessage());
                }
            } else if (cause instanceof StageWaitingException waiting) {
                waitForService(job, waiting);
            } else if (cause instanceof StageFatalException fatal) {
                log.warn("Stage {} of book {} failed for good: {}", job.stage(), job.bookId(), fatal.getMessage());
                if (jobs.fail(job, fatal.getMessage(), null)) {
                    int blocked = jobs.block(job.bookId(), registry.dependents(job.stage()));
                    log.warn("Stage {} of book {} is FAILED; {} stage(s) behind it are blocked", job.stage(),
                            job.bookId(), blocked);
                }
            } else {
                fail(job, cause);
            }
        }
    }

    /** Thrown inside a batched run to end the execution without a result: the stage waits for its batches. */
    private static final class BatchSuspended extends RuntimeException {
        final boolean submitted;

        BatchSuspended(boolean submitted) {
            super("Waiting for batches", null, false, false);
            this.submitted = submitted;
        }
    }

    /**
     * Thrown inside a batched run when batch indexing cannot finish: a book in BATCH mode never makes online calls for
     * batchable work on its own, so the stage stops in BATCH_INCOMPLETE and the owner chooses.
     */
    private static final class BatchIncomplete extends RuntimeException {
        BatchIncomplete(String message) {
            super(message, null, false, false);
        }
    }

    private BatchIncomplete incomplete(UUID book, String stage, String reason) {
        String progress = batches.tally(book, stage).filter(t -> t.requests() > 0)
                .map(t -> ", " + t.answered() + " of " + t.requests() + " requests done").orElse("");
        return new BatchIncomplete("Batch indexing could not finish: " + reason + progress);
    }

    /**
     * One round of a stage that can use batches. The results of batches that ended are applied in either mode (a book
     * switched to {@code SYNC} keeps what the vendor already answered). In {@code BATCH} mode, if something is still
     * missing and the vendor can batch it and the rounds are not used up, it is submitted and the job suspends;
     * otherwise the stage finishes the work online (it only does what is missing) and completes.
     */
    private StageOutcome runWithBatches(ClaimedJob job, Stage stage, RunContext context) throws Exception {
        stage.prepare(context);
        UUID book = job.bookId().value();
        String key = job.stage().value();
        List<BatchGateway.Settled> settled = batches.settled(book, key);
        if (!settled.isEmpty()) {
            stage.applyBatchResults(context, settled.stream().flatMap(s -> s.items().stream()).toList());
            batches.consume(settled.stream().map(BatchGateway.Settled::batchId).toList());
        }
        if (job.mode() != IndexingMode.BATCH) {
            return stage.runOnline(context);
        }
        if (batches.hasUnsettled(book, key)) {
            throw new BatchSuspended(false);
        }
        List<BatchGateway.Work> work = stage.toBatchRequests(context);
        if (work.isEmpty()) {
            return stage.runOnline(context); // nothing batchable is missing: only local work is left
        }
        if (!work.stream().allMatch(batches::supports)) {
            throw incomplete(book, key, "the vendor has no batch API for this work, or its key is not set");
        }
        if (jobs.batchRounds(job) >= properties.batchMaxRounds()) {
            throw incomplete(book, key, "the vendor did not answer every request in " + properties.batchMaxRounds()
                    + " rounds of batches");
        }
        if (stage.proceedsWhileOwnerDecides() && jobs.waitsForOwner(job.bookId(), job.stage())) {
            // another stage of the book stopped for the owner's choice on batch indexing: no new vendor batch is
            // started behind that choice; the stage says so and looks again later
            throw new StageWaitingException("waiting for your decision on the batch indexing of this book before"
                    + " sending anything to the vendor's batch service", null);
        }
        context.checkActive();
        try {
            batches.submit(new BatchGateway.Owner(book, key, job.traceId()), work);
        } catch (ModelException e) {
            switch (e.code()) {
                case "VENDOR_AUTH_FAILED" -> throw new StageFatalException("The vendor rejected the API key for the "
                        + "batch of stage " + key + ". Fix the key and press Retry.", e);
                case "VENDOR_RATE_LIMITED", "MODEL_VENDOR_UNAVAILABLE", "MODEL_CALL_FAILED", "MODEL_CALL_TIMEOUT" ->
                        throw new StageWaitingException("the vendor's batch service is not answering ("
                                + e.getMessage() + ")", e);
                case "BATCH_NOT_AVAILABLE", "MODEL_REQUEST_REJECTED", "VENDOR_REDIRECT_REFUSED" ->
                        throw incomplete(book, key, e.getMessage());
                default -> throw e;
            }
        }
        throw new BatchSuspended(true);
    }

    /**
     * The stage waits for its batches: AWAITING_BATCH without a used attempt. When that is refused because the owner
     * switched the book to SYNC meanwhile, the batches are given up (what ended is kept) and the stage runs again; when
     * it is refused because the lease is gone, another execution owns the job and its batches: nothing is touched.
     */
    private void suspend(ClaimedJob job, BatchSuspended suspended) {
        if (jobs.awaitBatch(job, "Waiting for the vendor's batch results", suspended.submitted ? 1 : 0)) {
            log.info("Stage {} of book {} waits for its batches", job.stage(), job.bookId());
            return;
        }
        if (jobs.currentMode(job.bookId()) == IndexingMode.SYNC) {
            batches.abandon(job.bookId().value(), job.stage().value());
            jobs.release(job);
        } else {
            log.warn("Stage {} of book {} could not suspend: it no longer owns the job; its batches are left alone",
                    job.stage(), job.bookId());
        }
    }

    /**
     * Records how a stage ended and tells the stages around it. A degraded outcome (a fallback result because a vendor
     * call failed) is tried again with the normal backoff while attempts are left; the last attempt settles the job
     * DONE with the reason. A stage that completed after the stages that depend on it softly had finished queues them
     * again, so what they built on its previous output (a fallback made without it) is rebuilt once.
     *
     * @param tx the template to write with: inside the output transaction of a stage when it completes
     * @return false when the execution no longer owns the job
     */
    private boolean settle(ClaimedJob job, StageOutcome outcome, JdbcTemplate tx) {
        String reason = outcome.degradedReason();
        if (reason != null && job.attempt() < properties.maxAttempts()) {
            Instant retryAt = Instant.now().plus(properties.retryBackoff().multipliedBy(1L << (job.attempt() - 1)));
            log.warn("Stage {} of book {} ended degraded (attempt {} of {}), retrying: {}", job.stage(), job.bookId(),
                    job.attempt(), properties.maxAttempts(), reason);
            return jobs.degradeRetry(job, outcome.summary(), reason, retryAt);
        }
        String status = outcome.kind() == StageOutcome.Kind.SKIPPED ? "SKIPPED" : "DONE";
        if (!jobs.finish(job, status, outcome.summary(), registry.version(job.stage()), reason,
                registry.get(job.stage()).softAfter())) {
            return false;
        }
        if (reason != null) {
            log.warn("Stage {} of book {} ended degraded: {}", job.stage(), job.bookId(), reason);
        }
        if (!outcome.supplementary()) {
            JobRepository.requeue(tx, job.bookId(), registry.softDependents(job.stage()));
        }
        return true;
    }

    private boolean hasTextLayer(BookId bookId) {
        return jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM book_text WHERE book_id = :id AND NOT has_text_layer)")
                .param("id", bookId.value()).query(Boolean.class).single();
    }

    /**
     * A stage waits for an outside service: the job goes back to the queue after a pause that grows to half of the
     * time waited (between the minimum and maximum delay) without using an attempt; after the horizon it fails.
     */
    private void waitForService(ClaimedJob job, StageWaitingException waiting) {
        Instant since = jobs.waitingSince(job);
        Duration waited = since == null ? Duration.ZERO : Duration.between(since, Instant.now());
        if (waited.compareTo(properties.waitingHorizon()) > 0) {
            String message = waiting.getMessage() + " (gave up after waiting " + waited.toMinutes() + " minutes)";
            log.warn("Stage {} of book {} gave up waiting: {}", job.stage(), job.bookId(), message);
            if (jobs.fail(job, message, null)) {
                int blocked = jobs.block(job.bookId(), registry.dependents(job.stage()));
                log.warn("Stage {} of book {} is FAILED; {} stage(s) behind it are blocked", job.stage(), job.bookId(),
                        blocked);
            }
            return;
        }
        Duration pause = waited.dividedBy(2);
        if (pause.compareTo(properties.waitingMinDelay()) < 0) {
            pause = properties.waitingMinDelay();
        }
        if (pause.compareTo(properties.waitingMaxDelay()) > 0) {
            pause = properties.waitingMaxDelay();
        }
        log.warn("Stage {} of book {} waits for an outside service, next try in {}: {}", job.stage(), job.bookId(),
                pause, waiting.getMessage());
        jobs.waiting(job, "Waiting: " + waiting.getMessage(), Instant.now().plus(pause));
    }

    private void fail(ClaimedJob job, Throwable cause) {
        boolean last = job.attempt() >= properties.maxAttempts();
        Instant retryAt = last ? null
                : Instant.now().plus(properties.retryBackoff().multipliedBy(1L << (job.attempt() - 1)));
        log.warn("Stage {} of book {} failed (attempt {} of {}){}: {}", job.stage(), job.bookId(), job.attempt(),
                properties.maxAttempts(), last ? "" : ", retrying", cause.toString());
        log.debug("Stack of the failure of stage {}", job.stage(), cause);
        if (jobs.fail(job, describe(cause), retryAt) && last) {
            int blocked = jobs.block(job.bookId(), registry.dependents(job.stage()));
            log.warn("Stage {} of book {} is FAILED; {} stage(s) behind it are blocked", job.stage(), job.bookId(),
                    blocked);
        }
    }

    /** Why the execution stopped without failing, or null when the stage genuinely failed. */
    private Reason cancellation(Throwable cause, RunContext context) {
        if (cause instanceof StageCancelledException cancelled) {
            return cancelled.reason();
        }
        if (context.cancelled != null) {
            return context.cancelled; // an I/O error caused by the cancellation itself
        }
        if (stopping || Thread.currentThread().isInterrupted()) {
            return Reason.SHUTDOWN;
        }
        return null;
    }

    private static String describe(Throwable cause) {
        String message = cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        return SafeText.cut(message, 2000);
    }

    /** The execution of one claimed job, as seen by its stage. */
    private final class RunContext implements StageContext {

        private final ClaimedJob job;
        private volatile Instant leaseDeadline;
        volatile Reason cancelled;
        volatile StageOutcome completed;

        RunContext(ClaimedJob job) {
            this.job = job;
            this.leaseDeadline = Instant.now().plus(properties.lease());
        }

        @Override
        public BookId bookId() {
            return job.bookId();
        }

        @Override
        public IndexingMode mode() {
            return job.mode();
        }

        @Override
        public int attempt() {
            return job.attempt();
        }

        @Override
        public UUID traceId() {
            return job.traceId();
        }

        @Override
        public void checkActive() {
            if (cancelled != null) {
                throw new StageCancelledException(cancelled);
            }
            if (stopping || Thread.currentThread().isInterrupted()) {
                throw new StageCancelledException(Reason.SHUTDOWN);
            }
        }

        @Override
        public <T> T fenced(Function<JdbcTemplate, T> work) {
            checkActive();
            return transaction.execute(tx -> {
                lock("FOR SHARE");
                return work.apply(template);
            });
        }

        @Override
        public StageOutcome complete(Function<JdbcTemplate, StageOutcome> work) {
            checkActive();
            StageOutcome outcome = transaction.execute(tx -> {
                lock("FOR UPDATE");
                StageOutcome result = work.apply(template);
                if (!settle(job, result, template)) {
                    throw new StageCancelledException(Reason.LEASE_LOST);
                }
                return result;
            });
            completed = outcome;
            return outcome;
        }

        /** Verifies under a row lock that this execution still owns the job. */
        private void lock(String mode) {
            List<Integer> rows = template.queryForList("""
                    SELECT 1 FROM processing_job
                    WHERE id = ? AND status = 'RUNNING' AND lease_owner = ? AND claims = ? %s""".formatted(mode),
                    Integer.class, job.id(), job.owner(), job.claims());
            if (rows.isEmpty()) {
                cancelled = Reason.LEASE_LOST;
                throw new StageCancelledException(Reason.LEASE_LOST);
            }
        }

        /**
         * Renews the lease every third of its length. A failed renewal is retried until the lease would expire; when
         * it cannot be renewed in time, or the job is no longer ours, the run is flagged as lost.
         */
        void heartbeatLoop() {
            Duration interval = properties.lease().dividedBy(3);
            Duration pause = properties.lease().dividedBy(10).compareTo(Duration.ofSeconds(1)) < 0
                    ? properties.lease().dividedBy(10) : Duration.ofSeconds(1);
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.sleep(interval);
                    boolean renewed = false;
                    while (!renewed && Instant.now().isBefore(leaseDeadline)) {
                        try {
                            if (!jobs.heartbeat(job, properties.lease())) {
                                cancelled = Reason.LEASE_LOST;
                                return;
                            }
                            leaseDeadline = Instant.now().plus(properties.lease());
                            renewed = true;
                        } catch (RuntimeException e) {
                            log.warn("Heartbeat of job {} failed, retrying: {}", job.id(), e.toString());
                            Thread.sleep(pause);
                        }
                    }
                    if (!renewed) {
                        cancelled = Reason.LEASE_LOST;
                        return;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Recomputes {@code Book.indexingStatus} from the job rows. Serialised per book by an advisory lock, so two
     * workers finishing jobs of one book at the same time cannot write an outdated status last.
     */
    void refresh(BookId bookId) {
        transaction.executeWithoutResult(tx -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:id, 0))").param("id", bookId.value().toString())
                    .query().singleRow();
            List<String> statuses = jobs.rows(bookId).stream()
                    .filter(row -> registry.contains(row.stage()) && !registry.get(row.stage()).enrichment())
                    .map(JobRepository.JobRow::status).toList();
            boolean noTextLayer = jdbc.sql(
                    "SELECT EXISTS (SELECT 1 FROM book_text WHERE book_id = :id AND NOT has_text_layer)")
                    .param("id", bookId.value()).query(Boolean.class).single();
            progress.setStatus(bookId, aggregate(statuses, noTextLayer));
            batchHint(bookId);
            jobs.markRunnable(bookId, registry.predecessors(), registry.softPredecessors(),
                    registry.tolerantOfOwnerDecision());
        });
    }

    /** The grid card of a book that waits for vendor batches says when they were submitted and how far they are. */
    private void batchHint(BookId bookId) {
        Instant submitted = null;
        Integer done = null;
        Integer requests = null;
        boolean unconfirmed = false;
        for (var row : jobs.rows(bookId)) {
            if (!"AWAITING_BATCH".equals(row.status()) || !registry.contains(row.stage())
                    || registry.get(row.stage()).enrichment()) {
                continue;
            }
            var p = batches.progress(bookId.value(), row.stage().value());
            if (p.isEmpty()) {
                continue;
            }
            done = (done == null ? 0 : done) + p.get().done();
            requests = (requests == null ? 0 : requests) + p.get().requests();
            if (p.get().submittedAt() == null) {
                unconfirmed = true;
            } else if (submitted == null || p.get().submittedAt().isBefore(submitted)) {
                submitted = p.get().submittedAt();
            }
        }
        progress.setBatchHint(bookId, unconfirmed ? null : submitted, done, requests);
    }

    /** The state or progress of a batch changed: the card and the status of the book follow. */
    @org.springframework.context.event.EventListener
    void on(com.personallibrary.model.BatchProgressed event) {
        refresh(new BookId(event.bookId()));
    }

    /**
     * The status of a book from the states of its jobs, so that it is terminal exactly when its jobs are:
     * {@code FAILED} when a job failed (the stages behind it are blocked), {@code BATCH_INCOMPLETE} when a stage waits
     * for the owner's decision on batch indexing, otherwise {@code AWAITING_BATCH},
     * {@code RUNNING} (some work started or finished) or {@code PENDING} (nothing started) while any job is
     * unfinished, and once every job is {@code DONE} or {@code SKIPPED}: {@code NO_TEXT_LAYER} when the PDF has no
     * usable text, else {@code READY}. {@code READY} says that the registered stages finished; it says nothing about
     * chat or discovery availability.
     */
    public static IndexingStatus aggregate(List<String> jobStatuses, boolean noTextLayer) {
        if (jobStatuses.contains("FAILED")) {
            return IndexingStatus.FAILED;
        }
        if (jobStatuses.contains("BATCH_INCOMPLETE")) {
            return IndexingStatus.BATCH_INCOMPLETE;
        }
        if (jobStatuses.isEmpty() || jobStatuses.stream().allMatch("PENDING"::equals)) {
            return IndexingStatus.PENDING;
        }
        if (jobStatuses.stream().allMatch(s -> s.equals("DONE") || s.equals("SKIPPED"))) {
            return noTextLayer ? IndexingStatus.NO_TEXT_LAYER : IndexingStatus.READY;
        }
        return jobStatuses.contains("AWAITING_BATCH") ? IndexingStatus.AWAITING_BATCH : IndexingStatus.RUNNING;
    }

    /** Carries a checked exception of a stage out of the trace scope. */
    private static final class StageFailure extends RuntimeException {
        StageFailure(Exception cause) {
            super(cause);
        }
    }
}
