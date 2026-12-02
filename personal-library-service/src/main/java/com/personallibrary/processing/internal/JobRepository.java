package com.personallibrary.processing.internal;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the {@code processing_job} table: enqueueing, claiming with leases, state transitions.
 *
 * <p>Every transition made by a running execution is fenced by {@code (lease_owner, claims)}: {@code claims} grows with
 * every reservation, so an execution whose job was taken over by another worker (or by the same worker again) matches
 * no row.
 */
@Repository
class JobRepository {

    /**
     * A job a worker reserved. {@code claims} and {@code owner} fence the execution; {@code failures} is the number
     * of earlier failed executions (the next one is attempt {@code failures + 1}).
     */
    record ClaimedJob(UUID id, BookId bookId, StageKey stage, IndexingMode mode, int claims, int failures, UUID traceId,
            String owner) {
        int attempt() {
            return failures + 1;
        }
    }

    /** A job that was failed because its workers kept disappearing. */
    record Abandoned(BookId bookId, StageKey stage) {
    }

    /** A job row as shown to clients. */
    record JobRow(StageKey stage, String status, int attempts, Instant startedAt, Instant finishedAt, String summary,
            String error, String degradedReason) {
    }

    private final JdbcClient jdbc;

    JobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Creates a PENDING job for every stage the book does not have one for yet, at the stage's current code version
     * (a job that was never run is not outdated). Returns how many were created.
     */
    int ensureJobs(BookId bookId, IndexingMode mode, Map<StageKey, Integer> stageVersions) {
        int created = 0;
        for (var stage : stageVersions.entrySet()) {
            created += jdbc.sql("""
                    INSERT INTO processing_job (id, book_id, stage, mode, status, trace_id, stage_version)
                    VALUES (:id, :book, :stage, :mode, 'PENDING', :trace, :version)
                    ON CONFLICT (book_id, stage) DO NOTHING""")
                    .param("id", UuidV7.generate()).param("book", bookId.value()).param("stage", stage.getKey().value())
                    .param("mode", mode.name()).param("trace", UuidV7.generate()).param("version", stage.getValue())
                    .update();
        }
        return created;
    }

    /**
     * Reserves the oldest job that is due and whose predecessors are finished, taking core jobs before enrichment jobs.
     * Due means a PENDING job whose {@code run_after} passed, or a RUNNING one whose lease expired (its worker is gone:
     * a reclaim, not a failure). Concurrent workers skip locked rows.
     *
     * <p>Two passes of one query, oldest first ({@code created_at, id}) in both. The first considers the jobs of core
     * stages and the enrichment jobs that have been runnable for {@code enrichmentMaxWait}: both {@code run_after} and
     * {@code runnable_since} (see {@link #markRunnable}) are that old, so a long core phase does not promote a job
     * whose predecessors finished recently. The second pass, reached only when the first finds nothing, considers
     * every job.
     * The planner reads the active rows of {@code processing_job_claim_idx} (PENDING and RUNNING only) and sorts them,
     * so a pass costs time proportional to the number of active jobs, as the claim did before the split.
     *
     * @param predecessors every registered stage with its predecessors; jobs of other stages are ignored
     * @param versions     the current code version of every stage; a claimed job records the version it runs with
     * @param enrichment   the enrichment stages; their jobs are taken only when no core job is runnable
     * @param enrichmentMaxWait after this wait an enrichment job counts as a core one; zero: never
     * @param onlyBook     restricts the claim to one book (tests); null: any book
     */
    Optional<ClaimedJob> claim(String owner, Duration lease, Map<StageKey, Set<StageKey>> predecessors,
            Map<StageKey, Set<StageKey>> softPredecessors, Set<StageKey> tolerant, Set<StageKey> enrichment,
            Duration enrichmentMaxWait, Map<StageKey, Integer> versions, BookId onlyBook) {
        String deps = depsValues(predecessors, softPredecessors, tolerant, enrichment, versions);
        if (deps.isEmpty()) {
            return Optional.empty();
        }
        var core = claim(owner, lease, deps, enrichment, enrichmentMaxWait, false, onlyBook);
        return core.isPresent() ? core : claim(owner, lease, deps, enrichment, enrichmentMaxWait, true, onlyBook);
    }

    /** The stage graph as the rows of the {@code deps} CTE. Stage keys match [A-Z][A-Z0-9_]*, so inlining is safe. */
    private static String depsValues(Map<StageKey, Set<StageKey>> predecessors,
            Map<StageKey, Set<StageKey>> softPredecessors, Set<StageKey> tolerant, Set<StageKey> enrichment,
            Map<StageKey, Integer> versions) {
        return predecessors.entrySet().stream()
                .map(e -> "('" + e.getKey().value() + "', " + array(e.getValue()) + ", "
                        + array(softPredecessors.getOrDefault(e.getKey(), Set.of())) + ", "
                        + versions.getOrDefault(e.getKey(), 1) + ", " + tolerant.contains(e.getKey()) + ", "
                        + enrichment.contains(e.getKey()) + ")")
                .collect(Collectors.joining(", "));
    }

    /**
     * Keeps {@code runnable_since} of the book's jobs: the moment a PENDING job's predecessors were all finished (set
     * once, kept while they stay so), NULL while it waits for one. Called after every state change of the book, so the
     * claim can tell how long an enrichment job has been runnable without looking at its predecessors.
     */
    void markRunnable(BookId bookId, Map<StageKey, Set<StageKey>> predecessors,
            Map<StageKey, Set<StageKey>> softPredecessors, Set<StageKey> tolerant) {
        String deps = depsValues(predecessors, softPredecessors, tolerant, Set.of(), Map.of());
        if (deps.isEmpty()) {
            return;
        }
        jdbc.sql("""
                WITH deps(stage, after, soft, version, tolerant, enrichment) AS (VALUES %s)
                UPDATE processing_job j
                SET runnable_since = CASE WHEN r.runnable THEN coalesce(j.runnable_since, now()) END
                FROM (SELECT c.id, NOT EXISTS (SELECT 1 FROM processing_job p
                                               WHERE p.book_id = c.book_id AND p.stage = ANY (d.after)
                                                 AND p.status NOT IN ('DONE', 'SKIPPED'))
                          AND NOT EXISTS (SELECT 1 FROM processing_job p
                                          WHERE p.book_id = c.book_id AND p.stage = ANY (d.soft)
                                            AND p.status NOT IN ('DONE', 'SKIPPED', 'FAILED', 'BLOCKED')
                                            AND NOT (d.tolerant AND p.status = 'BATCH_INCOMPLETE')) AS runnable
                      FROM processing_job c JOIN deps d ON d.stage = c.stage
                      WHERE c.book_id = :book AND c.status = 'PENDING') r
                WHERE j.id = r.id
                  AND j.runnable_since IS DISTINCT FROM CASE WHEN r.runnable THEN coalesce(j.runnable_since, now()) END
                """.formatted(deps)).param("book", bookId.value()).update();
    }

    private Optional<ClaimedJob> claim(String owner, Duration lease, String deps, Set<StageKey> enrichment,
            Duration enrichmentMaxWait, boolean anyJob, BookId onlyBook) {
        return jdbc.sql("""
                WITH deps(stage, after, soft, version, tolerant, enrichment) AS (VALUES %s)
                UPDATE processing_job j
                SET reclaims = j.reclaims + CASE WHEN j.status = 'RUNNING' THEN 1 ELSE 0 END,
                    status = 'RUNNING', claims = j.claims + 1, lease_owner = :owner,
                    lease_until = now() + make_interval(secs => :lease), started_at = now(), finished_at = NULL,
                    updated_at = now(), stage_version = (SELECT d.version FROM deps d WHERE d.stage = j.stage)
                WHERE j.id = (
                    SELECT c.id FROM processing_job c JOIN deps d ON d.stage = c.stage
                    WHERE (CAST(:onlyBook AS uuid) IS NULL OR c.book_id = CAST(:onlyBook AS uuid))
                      AND (:anyJob OR NOT d.enrichment
                           OR (:maxWait > 0 AND c.run_after < now() - make_interval(secs => :maxWait)
                               AND c.runnable_since < now() - make_interval(secs => :maxWait)))
                      AND ((c.status = 'PENDING' AND c.run_after <= now())
                           OR (c.status = 'RUNNING' AND c.lease_until < now()))
                      AND NOT EXISTS (SELECT 1 FROM processing_job p
                                      WHERE p.book_id = c.book_id AND p.stage = ANY (d.after)
                                        AND p.status NOT IN ('DONE', 'SKIPPED'))
                      AND NOT EXISTS (SELECT 1 FROM processing_job p
                                      WHERE p.book_id = c.book_id AND p.stage = ANY (d.soft)
                                        AND p.status NOT IN ('DONE', 'SKIPPED', 'FAILED', 'BLOCKED')
                                        AND NOT (d.tolerant AND p.status = 'BATCH_INCOMPLETE'))
                    ORDER BY c.created_at, c.id
                    FOR UPDATE OF c SKIP LOCKED
                    LIMIT 1)
                RETURNING j.id, j.book_id, j.stage, (SELECT b.indexing_mode FROM book b WHERE b.id = j.book_id) AS mode,
                    j.claims, j.attempts, j.trace_id""".formatted(deps))
                .param("owner", owner).param("lease", lease.toMillis() / 1000.0).param("anyJob", anyJob)
                .param("maxWait", enrichmentMaxWait.toMillis() / 1000.0)
                .param("onlyBook", onlyBook == null ? null : onlyBook.value(), java.sql.Types.OTHER)
                .query((rs, n) -> new ClaimedJob(rs.getObject("id", UUID.class),
                        new BookId(rs.getObject("book_id", UUID.class)), new StageKey(rs.getString("stage")),
                        IndexingMode.valueOf(rs.getString("mode")), rs.getInt("claims"), rs.getInt("attempts"),
                        rs.getObject("trace_id", UUID.class), owner))
                .optional();
    }

    /** Whether another stage of the book is waiting for the owner's decision on batch indexing. */
    boolean waitsForOwner(BookId bookId, StageKey except) {
        return jdbc.sql("""
                SELECT count(*) FROM processing_job
                WHERE book_id = :book AND status = 'BATCH_INCOMPLETE' AND stage <> :stage""")
                .param("book", bookId.value()).param("stage", except.value()).query(Long.class).single() > 0;
    }

    private static String array(Set<StageKey> keys) {
        return "ARRAY[" + keys.stream().map(k -> "'" + k.value() + "'").collect(Collectors.joining(","))
                + "]::text[]";
    }

    /** Extends the lease while the job is still ours. Returns false when it was taken over. */
    boolean heartbeat(ClaimedJob job, Duration lease) {
        return jdbc.sql("""
                UPDATE processing_job SET lease_until = now() + make_interval(secs => :lease), updated_at = now()
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("lease", lease.toMillis() / 1000.0).param("id", job.id()).param("owner", job.owner())
                .param("claims", job.claims()).update() > 0;
    }

    /**
     * Marks the job DONE or SKIPPED (with the degraded reason, if any) if this execution still owns it. Stages that
     * complete through {@code StageContext.complete} have done this in their output transaction already.
     *
     * <p>When a soft predecessor finished after this execution started (it ran again while this one was running), the
     * result was built on its previous output: the job goes back to PENDING instead and runs once more.
     *
     * @return false when the execution no longer owns the job
     */
    boolean finish(ClaimedJob job, String status, String summary, int stageVersion, String degradedReason,
            Collection<StageKey> softPredecessors) {
        return jdbc.sql("""
                UPDATE processing_job j
                SET status = CASE WHEN s.stale THEN 'PENDING' ELSE :status END, summary = :summary, error = NULL,
                    attempts = CASE WHEN s.stale THEN 0 ELSE j.attempts END,
                    run_after = CASE WHEN s.stale THEN now() ELSE j.run_after END,
                    degraded_reason = CASE WHEN s.stale THEN NULL ELSE :degraded END,
                    finished_at = CASE WHEN s.stale THEN NULL ELSE now() END, updated_at = now(),
                    lease_owner = NULL, lease_until = NULL, stage_version = :version,
                    waiting_since = NULL
                FROM (SELECT x.id, EXISTS (SELECT 1 FROM processing_job p
                                           WHERE p.book_id = x.book_id AND p.stage = ANY (:soft)
                                             AND p.status IN ('DONE', 'SKIPPED') AND p.finished_at > x.started_at)
                             AS stale
                      FROM processing_job x WHERE x.id = :id) s
                WHERE j.id = s.id AND j.status = 'RUNNING' AND j.lease_owner = :owner AND j.claims = :claims""")
                .param("status", status).param("summary", summary).param("version", stageVersion)
                .param("degraded", degradedReason).param("soft", keys(softPredecessors))
                .param("id", job.id()).param("owner", job.owner())
                .param("claims", job.claims()).update() > 0;
    }

    /**
     * Gives a degraded execution another attempt: attempts + 1, PENDING again after {@code retryAfter}. The summary and
     * the reason stay visible while it waits.
     */
    boolean degradeRetry(ClaimedJob job, String summary, String reason, Instant retryAfter) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'PENDING', summary = :summary, degraded_reason = :reason, error = NULL,
                    attempts = attempts + 1, run_after = :retry, updated_at = now(), lease_owner = NULL,
                    lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("summary", summary).param("reason", reason)
                .param("retry", Timestamp.from(retryAfter), java.sql.Types.TIMESTAMP).param("id", job.id())
                .param("owner", job.owner()).param("claims", job.claims()).update() > 0;
    }

    private static String[] keys(Collection<StageKey> stages) {
        return stages.stream().map(StageKey::value).toArray(String[]::new);
    }

    /** When the job began waiting for an outside service; null when it is not waiting. */
    Instant waitingSince(ClaimedJob job) {
        return jdbc.sql("SELECT waiting_since FROM processing_job WHERE id = :id").param("id", job.id())
                .query((rs, n) -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant()).optional()
                .orElse(null);
    }

    /**
     * The execution waits for an outside service: PENDING again after {@code retryAfter} without a failure counted, the
     * summary says what it waits for, {@code waiting_since} keeps the first moment.
     */
    boolean waiting(ClaimedJob job, String summary, Instant retryAfter) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'PENDING', summary = :summary, error = NULL, run_after = :retry,
                    waiting_since = coalesce(waiting_since, now()), updated_at = now(), lease_owner = NULL,
                    lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("summary", summary).param("retry", Timestamp.from(retryAfter), java.sql.Types.TIMESTAMP)
                .param("id", job.id()).param("owner", job.owner()).param("claims", job.claims()).update() > 0;
    }

    /**
     * The execution found its turn taken by another book's (a stage that runs alone): PENDING again after
     * {@code retryAfter}, no attempt used, {@code waiting_since} untouched (this is not an outside service, so there is no
     * horizon), the summary says what it waits for.
     */
    boolean busy(ClaimedJob job, String summary, Instant retryAfter) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'PENDING', summary = :summary, error = NULL, run_after = :retry, updated_at = now(),
                    lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("summary", summary).param("retry", Timestamp.from(retryAfter), java.sql.Types.TIMESTAMP)
                .param("id", job.id()).param("owner", job.owner()).param("claims", job.claims()).update() > 0;
    }

    /** Makes a queued job due now (the turn it waits for came free); a job that is not waiting is left alone. */
    int runSoon(BookId bookId, StageKey stage) {
        return jdbc.sql("""
                UPDATE processing_job SET run_after = now(), updated_at = now()
                WHERE book_id = :book AND stage = :stage AND status = 'PENDING' AND run_after > now()""")
                .param("book", bookId.value()).param("stage", stage.value()).update();
    }

    /** Records a failed execution: attempts + 1, back to PENDING after {@code retryAfter}, or FAILED when it is null. */
    boolean fail(ClaimedJob job, String error, Instant retryAfter) {
        Timestamp retry = retryAfter == null ? null : Timestamp.from(retryAfter);
        return jdbc.sql("""
                UPDATE processing_job
                SET status = CASE WHEN :final THEN 'FAILED' ELSE 'PENDING' END, error = :error,
                    attempts = attempts + 1, run_after = coalesce(:retry, run_after), updated_at = now(),
                    finished_at = CASE WHEN :final THEN now() END, lease_owner = NULL, lease_until = NULL,
                    degraded_reason = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("final", retryAfter == null).param("error", error).param("retry", retry, java.sql.Types.TIMESTAMP)
                .param("id", job.id()).param("owner", job.owner()).param("claims", job.claims()).update() > 0;
    }

    /** Gives the job back without counting a failure (shutdown): PENDING and due at once. */
    boolean release(ClaimedJob job) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'PENDING', run_after = now(), updated_at = now(), lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims""")
                .param("id", job.id()).param("owner", job.owner()).param("claims", job.claims()).update() > 0;
    }

    /**
     * The execution submitted batch work (or found it in flight) and suspends: AWAITING_BATCH, no attempt used, the
     * lease released. Only while the owner still wants batch indexing for the book: returns false when the book
     * switched to synchronous indexing meanwhile or this execution no longer owns the job.
     *
     * @param newRound 1 when this execution submitted a new round of batches, else 0
     */
    boolean awaitBatch(ClaimedJob job, String summary, int newRound) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'AWAITING_BATCH', summary = :summary, error = NULL,
                    batch_rounds = batch_rounds + :round, updated_at = now(), lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims
                  AND (SELECT b.indexing_mode FROM book b WHERE b.id = book_id) = 'BATCH'""")
                .param("summary", summary).param("round", newRound).param("id", job.id()).param("owner", job.owner())
                .param("claims", job.claims()).update() > 0;
    }

    /**
     * Batch indexing cannot finish (the rounds are used up, or the vendor does not take batch requests): the job waits
     * for the owner in BATCH_INCOMPLETE, with no attempt used and the lease released. Only while the book is still in
     * BATCH mode and this execution owns the job; false otherwise.
     */
    boolean batchIncomplete(ClaimedJob job, String summary) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'BATCH_INCOMPLETE', summary = :summary, error = NULL,
                    updated_at = now(), lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND claims = :claims
                  AND (SELECT b.indexing_mode FROM book b WHERE b.id = book_id) = 'BATCH'""")
                .param("summary", summary).param("id", job.id()).param("owner", job.owner())
                .param("claims", job.claims()).update() > 0;
    }

    /** Releases the stages that wait for the owner's decision: they run again (the book is now synchronous). */
    int wakeIncomplete(BookId bookId) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'PENDING', run_after = now(), updated_at = now(), error = NULL
                WHERE book_id = :book AND status = 'BATCH_INCOMPLETE'""")
                .param("book", bookId.value()).update();
    }

    /** The book's indexing mode now (the claimed job carries the mode it started with). */
    IndexingMode currentMode(BookId bookId) {
        return IndexingMode.valueOf(jdbc.sql("SELECT indexing_mode FROM book WHERE id = :id")
                .param("id", bookId.value()).query(String.class).single());
    }

    /** Batch rounds the job has used so far (a round is one submit of batches for it). */
    int batchRounds(ClaimedJob job) {
        return jdbc.sql("SELECT batch_rounds FROM processing_job WHERE id = :id").param("id", job.id())
                .query(Integer.class).single();
    }

    record Awaiting(BookId bookId, StageKey stage) {
    }

    /** The jobs that wait for batches. */
    List<Awaiting> awaitingBatch() {
        return jdbc.sql("SELECT book_id, stage FROM processing_job WHERE status = 'AWAITING_BATCH'")
                .query((rs, n) -> new Awaiting(new BookId(rs.getObject("book_id", UUID.class)),
                        new StageKey(rs.getString("stage")))).list();
    }

    /** Puts a job that waited for batches back in the queue, due now, without using an attempt. */
    int wake(BookId bookId, StageKey stage) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'PENDING', run_after = now(), updated_at = now()
                WHERE book_id = :book AND stage = :stage AND status = 'AWAITING_BATCH'""")
                .param("book", bookId.value()).param("stage", stage.value()).update();
    }

    /** Keeps the mode shown with the jobs in step with the book's. */
    void setMode(BookId bookId, IndexingMode mode) {
        jdbc.sql("UPDATE processing_job SET mode = :mode WHERE book_id = :book AND mode <> :mode")
                .param("mode", mode.name()).param("book", bookId.value()).update();
    }

    /** Fails jobs whose lease expired after the last allowed takeover; returns the affected books. */
    List<Abandoned> failAbandoned(int maxReclaims) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'FAILED', error = 'The worker stopped without finishing, ' || reclaims || ' times',
                    finished_at = now(), updated_at = now(), lease_owner = NULL, lease_until = NULL,
                    degraded_reason = NULL
                WHERE status = 'RUNNING' AND lease_until < now() AND reclaims >= :max
                RETURNING book_id, stage""")
                .param("max", maxReclaims).query((rs, n) -> new Abandoned(new BookId(rs.getObject("book_id", UUID.class)),
                        new StageKey(rs.getString("stage")))).list();
    }

    /** Marks the still-waiting stages behind a failed one BLOCKED, so the claim query stops looking at them. */
    int block(BookId bookId, Collection<StageKey> stages) {
        if (stages.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE processing_job SET status = 'BLOCKED', updated_at = now()
                WHERE book_id = :book AND status = 'PENDING' AND stage = ANY (:stages)""")
                .param("book", bookId.value()).param("stages", stages.stream().map(StageKey::value).toArray(String[]::new))
                .update();
    }

    /**
     * Puts the FAILED and BLOCKED jobs of a book, and the DONE ones that ended degraded, back to PENDING with a fresh
     * budget. Returns how many.
     */
    int retryFailed(BookId bookId) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'PENDING', attempts = 0, reclaims = 0, error = NULL, waiting_since = NULL,
                    degraded_reason = NULL, run_after = now(), finished_at = NULL, updated_at = now(), batch_rounds = 0
                WHERE book_id = :book AND (status IN ('FAILED', 'BLOCKED', 'BATCH_INCOMPLETE')
                                           OR (status = 'DONE' AND degraded_reason IS NOT NULL))""")
                .param("book", bookId.value()).update();
    }

    /** A finished job with the version of its stage code. */
    record Finished(StageKey stage, String status, int stageVersion, String degradedReason) {
    }

    List<Finished> finished(BookId bookId) {
        return jdbc.sql("""
                SELECT stage, status, stage_version, degraded_reason FROM processing_job
                WHERE book_id = :book AND status IN ('DONE', 'SKIPPED', 'FAILED', 'BLOCKED')""")
                .param("book", bookId.value())
                .query((rs, n) -> new Finished(new StageKey(rs.getString("stage")), rs.getString("status"),
                        rs.getInt("stage_version"), rs.getString("degraded_reason"))).list();
    }

    /**
     * Puts the finished (DONE, SKIPPED, FAILED, BLOCKED) jobs of these stages back in the queue with a fresh budget.
     * A job that is running or waiting is left alone. Returns how many were queued.
     */
    int requeue(BookId bookId, Collection<StageKey> stages) {
        if (stages.isEmpty()) {
            return 0;
        }
        return jdbc.sql(REQUEUE).param("book", bookId.value())
                .param("stages", stages.stream().map(StageKey::value).toArray(String[]::new)).update();
    }

    private static final String REQUEUE = """
            UPDATE processing_job SET status = 'PENDING', attempts = 0, reclaims = 0, error = NULL, waiting_since = NULL,
                degraded_reason = NULL, run_after = now(), finished_at = NULL, updated_at = now(), batch_rounds = 0
            WHERE book_id = :book AND stage = ANY (:stages) AND status IN ('DONE', 'SKIPPED', 'FAILED', 'BLOCKED')""";

    /** Same as {@link #requeue(BookId, Collection)}, inside the transaction of the caller (a stage's output). */
    static int requeue(org.springframework.jdbc.core.JdbcTemplate template, BookId bookId,
            Collection<StageKey> stages) {
        if (stages.isEmpty()) {
            return 0;
        }
        return template.update(REQUEUE.replace(":book", "?").replace(":stages", "?::text[]"), bookId.value(),
                stages.stream().map(StageKey::value).toArray(String[]::new));
    }

    List<JobRow> rows(BookId bookId) {
        return jdbc.sql("""
                SELECT stage, status, attempts, started_at, finished_at, summary, error, degraded_reason
                FROM processing_job WHERE book_id = :book""").param("book", bookId.value())
                .query((rs, n) -> new JobRow(new StageKey(rs.getString("stage")), rs.getString("status"),
                        rs.getInt("attempts"), instant(rs.getTimestamp("started_at")),
                        instant(rs.getTimestamp("finished_at")), rs.getString("summary"), rs.getString("error"),
                        rs.getString("degraded_reason")))
                .list();
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
