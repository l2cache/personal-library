package com.personallibrary.processing.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.model.TraceContext;
import com.personallibrary.processing.ProcessingView;
import com.personallibrary.processing.ProcessingView.StageView;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.internal.JobRepository.ClaimedJob;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the stage jobs: claims the next due job whose predecessors finished, executes its stage with a lease that a
 * heartbeat keeps alive, records the outcome and keeps {@code Book.indexingStatus} in step with the job states.
 *
 * <p>State changes are fenced by owner and attempt number, so an execution whose lease was taken over (a stalled
 * process that wakes up later) cannot overwrite the state written by its successor. A stage's own output is written
 * by the stage in its own transaction; the engine never holds a transaction while a stage runs.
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
    private final TransactionTemplate transaction;
    private final String owner = "engine-" + UUID.randomUUID();

    JobEngine(JobRepository jobs, StageRegistry registry, ProcessingProperties properties, BookService books,
            IndexingProgress progress, JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jobs = jobs;
        this.registry = registry;
        this.properties = properties;
        this.books = books;
        this.progress = progress;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Creates the jobs of every registered stage the book lacks and refreshes its status. Idempotent. */
    public void enqueue(BookId bookId, IndexingMode mode) {
        if (jobs.ensureJobs(bookId, mode, registry.order()) > 0) {
            log.info("Queued {} processing stage(s) for book {}", registry.order().size(), bookId);
        }
        refresh(bookId);
    }

    /** Puts the failed stages of a book back in the queue. Returns how many. */
    public int retryFailed(BookId bookId) {
        int count = jobs.retryFailed(bookId);
        refresh(bookId);
        return count;
    }

    public ProcessingView view(BookId bookId) {
        var book = books.get(bookId).book();
        List<StageView> stages = jobs.rows(bookId).stream()
                .filter(row -> registry.contains(row.stage()))
                .sorted(Comparator.comparingInt(row -> registry.order().indexOf(row.stage())))
                .map(row -> new StageView(row.stage(), registry.get(row.stage()).after(), row.status(), row.attempts(),
                        row.startedAt(), row.finishedAt(), row.summary(), row.error()))
                .toList();
        return new ProcessingView(book.indexingStatus(), book.indexingMode(), stages);
    }

    /** Claims and runs one job. Returns false when no job was due. */
    public boolean runOne() {
        for (BookId stranded : jobs.failExhausted(properties.maxAttempts())) {
            refresh(stranded);
        }
        var claimed = jobs.claim(owner, properties.lease(), registry.predecessors());
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedJob job = claimed.get();
        refresh(job.bookId());
        execute(job);
        refresh(job.bookId());
        return true;
    }

    /** Runs jobs until none is due (jobs waiting for a retry delay are not due). Returns how many ran. */
    public int runUntilIdle() {
        int ran = 0;
        while (runOne()) {
            ran++;
        }
        return ran;
    }

    private void execute(ClaimedJob job) {
        Stage stage = registry.get(job.stage());
        StageContext context = new StageContext(job.bookId(), job.mode(), job.attempts(), job.traceId());
        Thread heartbeat = Thread.ofVirtual().name("job-heartbeat").start(() -> beat(job));
        try {
            StageOutcome outcome = TraceContext.run(job.traceId(), () -> {
                try {
                    stage.prepare(context);
                    return stage.runOnline(context);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new StageFailure(e);
                }
            });
            heartbeat.interrupt();
            String status = outcome.kind() == StageOutcome.Kind.SKIPPED ? "SKIPPED" : "DONE";
            if (!jobs.finish(job, owner, status, outcome.summary())) {
                log.warn("Stage {} of book {} finished after its lease was taken over; the result is discarded",
                        job.stage(), job.bookId());
            }
        } catch (Throwable e) {
            heartbeat.interrupt();
            Throwable cause = e instanceof StageFailure && e.getCause() != null ? e.getCause() : e;
            boolean last = job.attempts() >= properties.maxAttempts();
            Instant retryAt = last ? null
                    : Instant.now().plus(properties.retryBackoff().multipliedBy(1L << (job.attempts() - 1)));
            log.warn("Stage {} of book {} failed (attempt {} of {}){}: {}", job.stage(), job.bookId(), job.attempts(),
                    properties.maxAttempts(), last ? "" : ", retrying", cause.toString());
            jobs.fail(job, owner, describe(cause), retryAt);
        }
    }

    private static String describe(Throwable cause) {
        String message = cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        return message.length() > 2000 ? message.substring(0, 2000) : message;
    }

    private void beat(ClaimedJob job) {
        Duration interval = properties.lease().dividedBy(3);
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(interval);
                if (!jobs.heartbeat(job, owner, properties.lease())) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Heartbeat of job {} failed: {}", job.id(), e.toString());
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
            List<String> statuses = jobs.rows(bookId).stream().filter(row -> registry.contains(row.stage()))
                    .map(JobRepository.JobRow::status).toList();
            boolean noTextLayer = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_text WHERE book_id = :id AND NOT has_text_layer)")
                    .param("id", bookId.value()).query(Boolean.class).single();
            progress.setStatus(bookId, aggregate(statuses, noTextLayer));
        });
    }

    /**
     * The status of a book from the states of its jobs: FAILED beats everything, then NO_TEXT_LAYER (a scan cannot be
     * indexed by any later stage), then AWAITING_BATCH, RUNNING (some work started or finished), READY (all
     * finished), PENDING (nothing started).
     */
    public static IndexingStatus aggregate(List<String> jobStatuses, boolean noTextLayer) {
        if (jobStatuses.contains("FAILED")) {
            return IndexingStatus.FAILED;
        }
        if (noTextLayer) {
            return IndexingStatus.NO_TEXT_LAYER;
        }
        if (jobStatuses.isEmpty() || jobStatuses.stream().allMatch("PENDING"::equals)) {
            return IndexingStatus.PENDING;
        }
        if (jobStatuses.contains("AWAITING_BATCH")) {
            return IndexingStatus.AWAITING_BATCH;
        }
        if (jobStatuses.stream().allMatch(s -> s.equals("DONE") || s.equals("SKIPPED"))) {
            return IndexingStatus.READY;
        }
        return IndexingStatus.RUNNING;
    }

    /** Carries a checked exception of a stage out of the trace scope. */
    private static final class StageFailure extends RuntimeException {
        StageFailure(Exception cause) {
            super(cause);
        }
    }
}
