package com.personallibrary.model.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL of {@code model_batch} and {@code model_batch_item}. */
@Repository
class BatchStore {

    /** A batch row. */
    record Row(UUID id, String vendor, String kind, String model, UUID bookId, String stage, UUID traceId,
            String status, String vendorBatchId, int requestCount, Instant preparedAt, Instant submittedAt,
            Instant expiresAt, int pollCount, Instant cancelRequestedAt) {
        boolean embeddings() {
            return "EMBEDDING".equals(kind);
        }
    }

    /** An item row. */
    record ItemRow(UUID batchId, String customId, int seq, String workKey, List<String> refs, String outputSchema,
            String status, String errorCode, String error, String result, UUID llmCallId) {
    }

    /** What a new item needs. */
    record NewItem(String customId, int seq, String workKey, List<String> refs, String outputSchema, UUID llmCallId) {
    }

    private static final String COLUMNS = """
            id, vendor, kind, model, book_id, stage, trace_id, status, vendor_batch_id, request_count, prepared_at,
            submitted_at, expires_at, poll_count, cancel_requested_at""";

    private final JdbcClient jdbc;

    BatchStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insertPrepared(UUID id, String vendor, String kind, String model, UUID bookId, String stage, UUID traceId,
            long bytes, Duration nextPoll, List<NewItem> items) {
        jdbc.sql("""
                INSERT INTO model_batch (id, vendor, kind, model, book_id, stage, trace_id, status, request_count,
                    input_bytes, next_poll_at)
                VALUES (:id, :vendor, :kind, :model, :book, :stage, :trace, 'PREPARED', :count, :bytes,
                    now() + make_interval(secs => :next))""")
                .param("id", id).param("vendor", vendor).param("kind", kind).param("model", model)
                .param("book", bookId).param("stage", stage).param("trace", traceId).param("count", items.size())
                .param("bytes", bytes).param("next", secs(nextPoll)).update();
        for (NewItem item : items) {
            jdbc.sql("""
                    INSERT INTO model_batch_item (batch_id, custom_id, seq, work_key, refs, output_schema, llm_call_id)
                    VALUES (:batch, :custom, :seq, :key, :refs, :schema, :call)""")
                    .param("batch", id).param("custom", item.customId()).param("seq", item.seq())
                    .param("key", item.workKey()).param("refs", item.refs().toArray(String[]::new))
                    .param("schema", item.outputSchema()).param("call", item.llmCallId()).update();
        }
    }

    boolean markSubmitted(UUID id, String vendorBatchId, Instant submittedAt, Instant expiresAt, Duration nextPoll) {
        return jdbc.sql("""
                UPDATE model_batch SET status = 'SUBMITTED', vendor_batch_id = :vendorId, submitted_at = :at,
                    expires_at = :expires, next_poll_at = now() + make_interval(secs => :next), poll_error = NULL
                WHERE id = :id AND status = 'PREPARED'""")
                .param("vendorId", vendorBatchId).param("at", Timestamp.from(submittedAt), java.sql.Types.TIMESTAMP)
                .param("expires", expiresAt == null ? null : Timestamp.from(expiresAt), java.sql.Types.TIMESTAMP)
                .param("next", secs(nextPoll)).param("id", id).update() > 0;
    }

    Optional<Row> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM model_batch WHERE id = :id").param("id", id)
                .query(this::row).optional();
    }

    /** The batches that are due for a poll, reserved for {@code lease}: nobody else gets them meanwhile. */
    List<Row> claimDue(int limit, Duration lease) {
        return jdbc.sql("""
                UPDATE model_batch SET next_poll_at = now() + make_interval(secs => :lease)
                WHERE id IN (SELECT id FROM model_batch WHERE status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING')
                             AND next_poll_at <= now() ORDER BY next_poll_at FOR UPDATE SKIP LOCKED LIMIT :limit)
                RETURNING """ + " " + COLUMNS).param("lease", lease.toMillis() / 1000.0).param("limit", limit)
                .query(this::row).list();
    }

    void recordPoll(UUID id, int done, int failed, String state, Duration nextPoll) {
        jdbc.sql("""
                UPDATE model_batch SET done_count = :done, failed_count = :failed, vendor_state = :state,
                    last_polled_at = now(), poll_count = poll_count + 1, poll_error = NULL, next_poll_at = now() + make_interval(secs => :next)
                WHERE id = :id AND status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING')""")
                .param("done", done).param("failed", failed).param("state", state)
                .param("next", secs(nextPoll)).param("id", id).update();
    }

    void recordPollError(UUID id, String error, Duration nextPoll) {
        jdbc.sql("""
                UPDATE model_batch SET poll_error = :error, last_polled_at = now(), poll_count = poll_count + 1,
                    next_poll_at = now() + make_interval(secs => :next)
                WHERE id = :id AND status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING')""")
                .param("error", error).param("next", secs(nextPoll))
                .param("id", id).update();
    }

    /** Next poll after {@code after}, on the database's clock (the clock that decides what is due). */
    void reschedule(UUID id, Duration after) {
        jdbc.sql("UPDATE model_batch SET next_poll_at = now() + make_interval(secs => :next) WHERE id = :id")
                .param("next", secs(after)).param("id", id).update();
    }

    /** The database's clock, which stamps {@code prepared_at} and decides what is due. */
    Instant dbNow() {
        return jdbc.sql("SELECT clock_timestamp()").query(java.time.OffsetDateTime.class).single().toInstant();
    }

    private static double secs(Duration d) {
        return d.toMillis() / 1000.0;
    }

    /**
     * The batch is being given up but the vendor has not confirmed an end: the poller keeps asking (and cancelling)
     * until it does. The stage does not wait for such a batch.
     */
    void markCancelPending(UUID id, Duration firstPoll) {
        jdbc.sql("""
                UPDATE model_batch SET status = 'CANCEL_PENDING', cancel_requested_at = coalesce(cancel_requested_at, now()),
                    next_poll_at = now() + make_interval(secs => :next)
                WHERE id = :id AND status IN ('PREPARED', 'SUBMITTED')""")
                .param("next", secs(firstPoll)).param("id", id).update();
    }

    /**
     * A vendor batch turned up for a row that was already given up (a submit that returned late, or one found by its
     * marker while cancelling): it is followed by id until the vendor confirms that it ended. False when the row has a
     * vendor batch already.
     */
    boolean adoptForCancel(UUID id, String vendorBatchId) {
        return jdbc.sql("""
                UPDATE model_batch SET status = 'CANCEL_PENDING', vendor_batch_id = :vendorId,
                    cancel_requested_at = coalesce(cancel_requested_at, now()), settled_at = NULL,
                    consumed_at = NULL, next_poll_at = now()
                WHERE id = :id AND vendor_batch_id IS NULL
                  AND status IN ('PREPARED', 'CANCEL_PENDING', 'LOST', 'FAILED', 'CANCELLED')""")
                .param("vendorId", vendorBatchId).param("id", id).update() > 0;
    }

    /** A batch whose cancellation ended without any answered request: closed and consumed. */
    void closeCancelled(UUID id) {
        jdbc.sql("""
                UPDATE model_batch SET status = 'CANCELLED', consumed_at = coalesce(consumed_at, now()),
                    settled_at = coalesce(settled_at, now())
                WHERE id = :id AND status IN ('COMPLETED', 'CANCEL_PENDING')""").param("id", id).update();
        jdbc.sql("UPDATE model_batch_item SET result = NULL WHERE batch_id = :id AND result IS NOT NULL")
                .param("id", id).update();
    }

    /** Distinct requests asked for the stage over all its batches, and how many of them have an answer. */
    Optional<TallyRow> tally(UUID bookId, String stage) {
        return jdbc.sql("""
                SELECT count(DISTINCT i.work_key) AS requests,
                       count(DISTINCT i.work_key) FILTER (WHERE i.status IN ('SUCCEEDED', 'INVALID')) AS answered,
                       (SELECT b2.vendor FROM model_batch b2 WHERE b2.book_id = :book AND b2.stage = :stage
                        ORDER BY b2.prepared_at DESC LIMIT 1) AS vendor
                FROM model_batch b JOIN model_batch_item i ON i.batch_id = b.id
                WHERE b.book_id = :book AND b.stage = :stage""").param("book", bookId).param("stage", stage)
                .query((rs, n) -> new TallyRow(rs.getString("vendor"), rs.getInt("requests"), rs.getInt("answered")))
                .optional().filter(t -> t.vendor() != null);
    }

    record TallyRow(String vendor, int requests, int answered) {
    }

    void requestCancel(UUID id) {
        jdbc.sql("UPDATE model_batch SET cancel_requested_at = coalesce(cancel_requested_at, now()) WHERE id = :id")
                .param("id", id).update();
    }

    List<ItemRow> items(UUID batchId) {
        return jdbc.sql("""
                SELECT batch_id, custom_id, seq, work_key, refs, output_schema, status, error_code, error,
                    result::text AS result, llm_call_id
                FROM model_batch_item WHERE batch_id = :id ORDER BY seq""").param("id", batchId)
                .query(this::item).list();
    }

    /** One item's final state; only an item that is still pending changes. */
    boolean settleItem(UUID batchId, String customId, String status, String errorCode, String error, String result) {
        return jdbc.sql("""
                UPDATE model_batch_item SET status = :status, error_code = :code, error = :error,
                    result = CAST(:result AS jsonb)
                WHERE batch_id = :batch AND custom_id = :custom AND status = 'PENDING'""")
                .param("status", status).param("code", errorCode).param("error", error).param("result", result)
                .param("batch", batchId).param("custom", customId).update() > 0;
    }

    /** Closes a batch: every item still pending gets {@code pendingStatus}, the batch the final status. */
    void settle(UUID id, String status, String pendingStatus, String pendingCode, String pendingError, String state,
            String error, boolean consumed) {
        jdbc.sql("""
                UPDATE model_batch_item SET status = :pending, error_code = :code, error = :pendingError
                WHERE batch_id = :id AND status = 'PENDING'""").param("pending", pendingStatus)
                .param("code", pendingCode).param("pendingError", pendingError).param("id", id).update();
        jdbc.sql("""
                UPDATE model_batch SET status = :status, vendor_state = coalesce(:state, vendor_state), error = :error,
                    settled_at = now(), consumed_at = CASE WHEN :consumed THEN now() ELSE consumed_at END,
                    done_count = (SELECT count(*) FROM model_batch_item i
                                  WHERE i.batch_id = model_batch.id AND i.status IN ('SUCCEEDED', 'INVALID')),
                    failed_count = (SELECT count(*) FROM model_batch_item i
                                    WHERE i.batch_id = model_batch.id AND i.status NOT IN ('SUCCEEDED', 'INVALID', 'PENDING')),
                    next_poll_at = now()
                WHERE id = :id AND status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING')""")
                .param("status", status).param("state", state).param("error", error).param("consumed", consumed)
                .param("id", id).update();
    }

    boolean hasUnsettled(UUID bookId, String stage) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM model_batch WHERE book_id = :book AND stage = :stage
                               AND status IN ('PREPARED', 'SUBMITTED'))""")
                .param("book", bookId).param("stage", stage).query(Boolean.class).single();
    }

    /** The stages of a book that have a batch which is prepared or submitted. */
    List<String> unsettledStages(UUID bookId) {
        return jdbc.sql("SELECT DISTINCT stage FROM model_batch WHERE book_id = :book"
                + " AND status IN ('PREPARED', 'SUBMITTED')").param("book", bookId).query(String.class).list();
    }

    List<Row> unsettled(UUID bookId, String stage) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM model_batch WHERE book_id = :book AND stage = :stage"
                + " AND status IN ('PREPARED', 'SUBMITTED') ORDER BY prepared_at")
                .param("book", bookId).param("stage", stage).query(this::row).list();
    }

    /** Settled batches that no stage consumed yet. */
    List<Row> settled(UUID bookId, String stage) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM model_batch WHERE book_id = :book AND stage = :stage"
                + " AND status NOT IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING') AND consumed_at IS NULL ORDER BY prepared_at")
                .param("book", bookId).param("stage", stage).query(this::row).list();
    }

    /** Everything the owner can still see of a stage: unsettled and settled-but-unconsumed batches. */
    List<Progress> progress(UUID bookId, String stage) {
        return jdbc.sql("""
                SELECT vendor, status, submitted_at, expires_at, request_count, done_count, failed_count,
                    poll_error, vendor_state, error
                FROM model_batch WHERE book_id = :book AND stage = :stage AND consumed_at IS NULL
                  AND status <> 'CANCEL_PENDING'
                ORDER BY prepared_at""").param("book", bookId).param("stage", stage)
                .query((rs, n) -> new Progress(rs.getString("vendor"), rs.getString("status"),
                        instant(rs.getTimestamp("submitted_at")), instant(rs.getTimestamp("expires_at")),
                        rs.getInt("request_count"), rs.getInt("done_count"), rs.getInt("failed_count"),
                        rs.getString("poll_error"), rs.getString("vendor_state"), rs.getString("error"))).list();
    }

    record Progress(String vendor, String status, Instant submittedAt, Instant expiresAt, int requests, int done,
            int failed, String pollError, String vendorState, String error) {
    }

    void consume(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        UUID[] array = ids.toArray(UUID[]::new);
        jdbc.sql("UPDATE model_batch SET consumed_at = coalesce(consumed_at, now()) WHERE id = ANY (:ids)")
                .param("ids", array).update();
        jdbc.sql("""
                UPDATE model_batch_item SET result = NULL WHERE batch_id = ANY (:ids) AND result IS NOT NULL""")
                .param("ids", array).update();
    }

    /** Vendor batch ids already known to us (a batch found at the vendor that is one of ours is not an orphan). */
    boolean knows(String vendor, String vendorBatchId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM model_batch WHERE vendor = :vendor AND vendor_batch_id = :id)")
                .param("vendor", vendor).param("id", vendorBatchId).query(Boolean.class).single();
    }

    /** The stages (book, stage) among the given pairs that have an unsettled batch. */
    List<String> unsettledOwners(Collection<UUID> books) {
        if (books.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT DISTINCT book_id || '/' || stage FROM model_batch
                WHERE book_id = ANY (:books) AND status IN ('PREPARED', 'SUBMITTED')""")
                .param("books", books.toArray(UUID[]::new)).query(String.class).list();
    }

    private Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("vendor"), rs.getString("kind"),
                rs.getString("model"), rs.getObject("book_id", UUID.class), rs.getString("stage"),
                rs.getObject("trace_id", UUID.class), rs.getString("status"), rs.getString("vendor_batch_id"),
                rs.getInt("request_count"), instant(rs.getTimestamp("prepared_at")),
                instant(rs.getTimestamp("submitted_at")), instant(rs.getTimestamp("expires_at")),
                rs.getInt("poll_count"), instant(rs.getTimestamp("cancel_requested_at")));
    }

    private ItemRow item(ResultSet rs, int n) throws SQLException {
        java.sql.Array refs = rs.getArray("refs");
        return new ItemRow(rs.getObject("batch_id", UUID.class), rs.getString("custom_id"), rs.getInt("seq"),
                rs.getString("work_key"), refs == null ? List.of() : List.of((String[]) refs.getArray()),
                rs.getString("output_schema"), rs.getString("status"), rs.getString("error_code"),
                rs.getString("error"), rs.getString("result"), rs.getObject("llm_call_id", UUID.class));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
