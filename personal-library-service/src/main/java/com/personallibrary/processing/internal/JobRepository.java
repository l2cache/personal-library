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

/** SQL of the {@code processing_job} table: enqueueing, claiming with leases, state transitions. */
@Repository
class JobRepository {

    /** A job a worker reserved. {@code attempts} counts this execution and fences later state changes. */
    record ClaimedJob(UUID id, BookId bookId, StageKey stage, IndexingMode mode, int attempts, UUID traceId) {
    }

    /** A job row as shown to clients. */
    record JobRow(StageKey stage, String status, int attempts, Instant startedAt, Instant finishedAt, String summary,
            String error) {
    }

    private final JdbcClient jdbc;

    JobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates a PENDING job for every stage the book does not have one for yet. Returns how many were created. */
    int ensureJobs(BookId bookId, IndexingMode mode, Collection<StageKey> stages) {
        int created = 0;
        for (StageKey stage : stages) {
            created += jdbc.sql("""
                    INSERT INTO processing_job (id, book_id, stage, mode, status, trace_id)
                    VALUES (:id, :book, :stage, :mode, 'PENDING', :trace)
                    ON CONFLICT (book_id, stage) DO NOTHING""")
                    .param("id", UuidV7.generate()).param("book", bookId.value()).param("stage", stage.value())
                    .param("mode", mode.name()).param("trace", UuidV7.generate()).update();
        }
        return created;
    }

    /**
     * Reserves the oldest job that is due and whose predecessors are finished: a PENDING job whose {@code run_after}
     * passed, or a RUNNING one whose lease expired (its worker is gone). Concurrent workers skip locked rows.
     *
     * @param predecessors every registered stage with its predecessors; jobs of other stages are ignored
     */
    Optional<ClaimedJob> claim(String owner, Duration lease, Map<StageKey, Set<StageKey>> predecessors) {
        // Stage keys are validated against [A-Z][A-Z0-9_]* by StageKey, so inlining them is safe.
        String deps = predecessors.entrySet().stream()
                .map(e -> "('" + e.getKey().value() + "', ARRAY[" + e.getValue().stream()
                        .map(k -> "'" + k.value() + "'").collect(Collectors.joining(",")) + "]::text[])")
                .collect(Collectors.joining(", "));
        if (deps.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                WITH deps(stage, after) AS (VALUES %s)
                UPDATE processing_job j
                SET status = 'RUNNING', attempts = j.attempts + 1, lease_owner = :owner,
                    lease_until = now() + make_interval(secs => :lease), started_at = now(), finished_at = NULL,
                    updated_at = now()
                WHERE j.id = (
                    SELECT c.id FROM processing_job c JOIN deps d ON d.stage = c.stage
                    WHERE ((c.status = 'PENDING' AND c.run_after <= now())
                           OR (c.status = 'RUNNING' AND c.lease_until < now()))
                      AND NOT EXISTS (SELECT 1 FROM processing_job p
                                      WHERE p.book_id = c.book_id AND p.stage = ANY (d.after)
                                        AND p.status NOT IN ('DONE', 'SKIPPED'))
                    ORDER BY c.created_at, c.id
                    FOR UPDATE OF c SKIP LOCKED
                    LIMIT 1)
                RETURNING j.id, j.book_id, j.stage, j.mode, j.attempts, j.trace_id""".formatted(deps))
                .param("owner", owner).param("lease", lease.toMillis() / 1000.0)
                .query((rs, n) -> new ClaimedJob(rs.getObject("id", UUID.class),
                        new BookId(rs.getObject("book_id", UUID.class)), new StageKey(rs.getString("stage")),
                        IndexingMode.valueOf(rs.getString("mode")), rs.getInt("attempts"),
                        rs.getObject("trace_id", UUID.class)))
                .optional();
    }

    /** Extends the lease while the job is still ours. Returns false when it was retaken. */
    boolean heartbeat(ClaimedJob job, String owner, Duration lease) {
        return jdbc.sql("""
                UPDATE processing_job SET lease_until = now() + make_interval(secs => :lease), updated_at = now()
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND attempts = :attempts""")
                .param("lease", lease.toMillis() / 1000.0).param("id", job.id()).param("owner", owner)
                .param("attempts", job.attempts()).update() > 0;
    }

    /** Marks the job DONE or SKIPPED if this execution still owns it. */
    boolean finish(ClaimedJob job, String owner, String status, String summary) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = :status, summary = :summary, error = NULL, finished_at = now(), updated_at = now(),
                    lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND attempts = :attempts""")
                .param("status", status).param("summary", summary).param("id", job.id()).param("owner", owner)
                .param("attempts", job.attempts()).update() > 0;
    }

    /** Records a failed attempt: back to PENDING after {@code retryAfter}, or FAILED when it is null. */
    boolean fail(ClaimedJob job, String owner, String error, Instant retryAfter) {
        Timestamp retry = retryAfter == null ? null : Timestamp.from(retryAfter);
        return jdbc.sql("""
                UPDATE processing_job
                SET status = CASE WHEN :final THEN 'FAILED' ELSE 'PENDING' END, error = :error,
                    run_after = coalesce(:retry, run_after), updated_at = now(),
                    finished_at = CASE WHEN :final THEN now() END, lease_owner = NULL, lease_until = NULL
                WHERE id = :id AND status = 'RUNNING' AND lease_owner = :owner AND attempts = :attempts""")
                .param("final", retryAfter == null).param("error", error).param("retry", retry, java.sql.Types.TIMESTAMP)
                .param("id", job.id()).param("owner", owner).param("attempts", job.attempts()).update() > 0;
    }

    /** Fails jobs whose lease expired after their last allowed attempt; returns the affected books. */
    List<BookId> failExhausted(int maxAttempts) {
        return jdbc.sql("""
                UPDATE processing_job
                SET status = 'FAILED', error = 'The worker stopped without finishing after ' || attempts || ' attempts',
                    finished_at = now(), updated_at = now(), lease_owner = NULL, lease_until = NULL
                WHERE status = 'RUNNING' AND lease_until < now() AND attempts >= :max
                RETURNING book_id""")
                .param("max", maxAttempts).query((rs, n) -> new BookId(rs.getObject("book_id", UUID.class))).list();
    }

    /** Puts the FAILED jobs of a book back to PENDING with a fresh attempt budget. Returns how many. */
    int retryFailed(BookId bookId) {
        return jdbc.sql("""
                UPDATE processing_job SET status = 'PENDING', attempts = 0, error = NULL, run_after = now(),
                    finished_at = NULL, updated_at = now()
                WHERE book_id = :book AND status = 'FAILED'""").param("book", bookId.value()).update();
    }

    List<JobRow> rows(BookId bookId) {
        return jdbc.sql("""
                SELECT stage, status, attempts, started_at, finished_at, summary, error
                FROM processing_job WHERE book_id = :book""").param("book", bookId.value())
                .query((rs, n) -> new JobRow(new StageKey(rs.getString("stage")), rs.getString("status"),
                        rs.getInt("attempts"), instant(rs.getTimestamp("started_at")),
                        instant(rs.getTimestamp("finished_at")), rs.getString("summary"), rs.getString("error")))
                .list();
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
