package com.personallibrary.model.internal;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.personallibrary.model.LlmCallDetail;
import com.personallibrary.model.LlmCallFilter;
import com.personallibrary.model.LlmCallPage;
import com.personallibrary.model.LlmCallQueries;
import com.personallibrary.model.LlmCallSummary;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.json.JsonMapper;

/**
 * Writes and reads the {@code llm_call} table. Rows are written in their own transaction so a caller's rollback never
 * erases the record of a call that was paid for. Payloads (request, response) are stored as they are, without limits.
 */
@Component
class LlmCallLog implements LlmCallQueries {

    private static final Logger log = LoggerFactory.getLogger(LlmCallLog.class);

    /** Columns of the list view: no request, response or result bodies. */
    private static final String SUMMARY_COLUMNS = """
            id, started_at, purpose, role, mode, prompt_id, prompt_version, vendor_requested, model_requested, vendor,
            model, status, input_tokens, output_tokens, latency_ms, trace_id, book_id, error""";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final TransactionTemplate requiresNew;

    LlmCallLog(JdbcClient jdbc, JsonMapper json, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.json = json;
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Stores the entry and returns its id; a failure to store is logged and returns null, because the log must never
     * replace the result or the error of the call it describes.
     */
    UUID writeQuietly(LlmCallEntry entry) {
        try {
            return write(entry);
        } catch (RuntimeException e) {
            log.error("The call log row {} could not be written: {}", entry.id, e.toString(), e);
            return null;
        }
    }

    /** Stores the entry and returns its id. */
    UUID write(LlmCallEntry e) {
        if (e.finishedAt == null && !"SUBMITTED".equals(e.status)) {
            e.timing(e.startedAt, Instant.now());
        }
        e.logged = true;
        requiresNew.executeWithoutResult(status -> jdbc.sql("""
                INSERT INTO llm_call (id, trace_id, parent_call_id, purpose, role, prompt_revision_id, prompt_id,
                    prompt_version, vendor_requested, model_requested, vendor, model, mode, parameters, request,
                    response, result, response_text, status, error, input_tokens, output_tokens, cache_read_tokens,
                    cache_write_tokens, reasoning_tokens, latency_ms, model_batch_id, batch_custom_id, book_id,
                    conversation_id, message_id, started_at, finished_at)
                VALUES (:id, :trace, :parent, :purpose, :role, :revision, :promptId, :promptVersion, :vendorReq,
                    :modelReq, :vendor, :model, :mode, CAST(:parameters AS jsonb), CAST(:request AS jsonb),
                    CAST(:response AS jsonb), CAST(:result AS jsonb), :responseText, :status, :error, :in, :out,
                    :cacheRead, :cacheWrite, :reasoning, :latency, :batchId, :customId, :book, :conversation,
                    :message, :started, :finished)
                """)
                .param("id", e.id).param("trace", e.context.traceId()).param("parent", e.context.parentCallId())
                .param("purpose", e.context.purpose()).param("role", e.role.key())
                .param("revision", e.prompt == null ? null : e.prompt.revisionId())
                .param("promptId", e.prompt == null ? null : e.prompt.id())
                .param("promptVersion", e.prompt == null ? null : e.prompt.version())
                .param("vendorReq", e.model.vendorRequested()).param("modelReq", e.model.modelRequested())
                .param("vendor", e.model.vendor())
                .param("model", e.answeringModel != null ? e.answeringModel : e.model.model())
                .param("mode", e.mode).param("parameters", toJson(e.parameters)).param("request", toJson(e.request))
                .param("response", e.response == null ? null : toJson(e.response))
                .param("result", e.result == null ? null : toJson(e.result)).param("responseText", PayloadText.escape(e.responseText))
                .param("status", e.status).param("error", PayloadText.escape(e.error)).param("in", e.usage.input())
                .param("out", e.usage.output()).param("cacheRead", e.usage.cacheRead())
                .param("cacheWrite", e.usage.cacheWrite()).param("reasoning", e.usage.reasoning())
                .param("latency", e.latencyMs).param("batchId", e.batchId).param("customId", e.batchCustomId)
                .param("book", e.context.bookId()).param("conversation", e.context.conversationId())
                .param("message", e.context.messageId())
                .param("started", OffsetDateTime.ofInstant(e.startedAt, ZoneOffset.UTC))
                .param("finished", e.finishedAt == null ? null : OffsetDateTime.ofInstant(e.finishedAt, ZoneOffset.UTC))
                .update());
        return e.id;
    }

    /**
     * Closes the row of a batch request that was logged as {@code SUBMITTED}: the vendor's answer (or why there is
     * none), the tokens from the batch result and the time it took from the submit. Idempotent: a row that is no longer
     * {@code SUBMITTED} is left alone.
     */
    void settleBatchRow(UUID id, String status, String error, TokenUsage usage, String answeringModel,
            String responseText, Object response, Object result) {
        TokenUsage tokens = usage == null ? TokenUsage.NONE : usage;
        requiresNew.executeWithoutResult(t -> jdbc.sql("""
                UPDATE llm_call SET status = :status, error = :error, input_tokens = :in, output_tokens = :out,
                    cache_read_tokens = :cacheRead, cache_write_tokens = :cacheWrite, reasoning_tokens = :reasoning,
                    model = coalesce(:model, model), response_text = :text,
                    response = CAST(:response AS jsonb), result = CAST(:result AS jsonb), finished_at = now(),
                    latency_ms = (extract(epoch FROM now() - started_at) * 1000)::bigint
                WHERE id = :id AND status = 'SUBMITTED'""")
                .param("status", status).param("error", PayloadText.escape(error)).param("in", tokens.input())
                .param("out", tokens.output()).param("cacheRead", tokens.cacheRead())
                .param("cacheWrite", tokens.cacheWrite()).param("reasoning", tokens.reasoning())
                .param("model", answeringModel).param("text", PayloadText.escape(responseText))
                .param("response", response == null ? null : toJson(response))
                .param("result", result == null ? null : toJson(result)).param("id", id).update());
    }

    private String toJson(Object value) {
        String text = json.writeValueAsString(value);
        if (!text.contains("u0000")) {
            return text;
        }
        return json.writeValueAsString(PayloadText.clean(json.valueToTree(value)));
    }

    @Override
    public LlmCallPage list(LlmCallFilter f, String cursor, int limit) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object[]> params = new ArrayList<>();
        add(where, params, "purpose = :purpose", "purpose", f.purpose());
        add(where, params, "prompt_id = :prompt", "prompt", f.prompt());
        add(where, params, "role = :role", "role", f.role());
        add(where, params, "vendor = :vendor", "vendor", f.vendor());
        add(where, params, "model = :model", "model", f.model());
        add(where, params, "book_id = :book", "book", f.book());
        add(where, params, "conversation_id = :conversation", "conversation", f.conversation());
        add(where, params, "trace_id = :trace", "trace", f.trace());
        add(where, params, "status = :status", "status", f.status());
        add(where, params, "started_at >= :from", "from",
                f.from() == null ? null : OffsetDateTime.ofInstant(f.from(), ZoneOffset.UTC));
        add(where, params, "started_at < :to", "to",
                f.to() == null ? null : OffsetDateTime.ofInstant(f.to(), ZoneOffset.UTC));
        if (cursor != null && !cursor.isBlank()) {
            Position position = decode(cursor);
            where.append(" AND (started_at, id) < (:cursorAt, :cursorId)");
            params.add(new Object[] { "cursorAt", OffsetDateTime.ofInstant(position.startedAt(), ZoneOffset.UTC) });
            params.add(new Object[] { "cursorId", position.id() });
        }

        var query = jdbc.sql("SELECT " + SUMMARY_COLUMNS + " FROM llm_call" + where
                + " ORDER BY started_at DESC, id DESC LIMIT :limit");
        for (Object[] p : params) {
            query = query.param((String) p[0], p[1]);
        }
        // One more row than asked for tells whether another page follows without counting the table.
        List<LlmCallSummary> rows = query.param("limit", limit + 1).query(this::summary).list();
        if (rows.size() <= limit) {
            return new LlmCallPage(rows, null);
        }
        List<LlmCallSummary> items = rows.subList(0, limit);
        LlmCallSummary last = items.get(limit - 1);
        return new LlmCallPage(List.copyOf(items), encode(last.startedAt(), last.id()));
    }

    private record Position(Instant startedAt, UUID id) {
    }

    private static String encode(Instant startedAt, UUID id) {
        long micros = ChronoUnit.MICROS.between(Instant.EPOCH, startedAt);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((micros + ":" + id).getBytes(StandardCharsets.UTF_8));
    }

    private static Position decode(String cursor) {
        try {
            String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int colon = text.indexOf(':');
            long micros = Long.parseLong(text.substring(0, colon));
            return new Position(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), UUID.fromString(text.substring(colon + 1)));
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The page cursor is not valid");
        }
    }

    private static void add(StringBuilder where, List<Object[]> params, String clause, String name, Object value) {
        if (value != null) {
            where.append(" AND ").append(clause);
            params.add(new Object[] { name, value });
        }
    }

    @Override
    public Optional<LlmCallDetail> find(UUID id) {
        return jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", id).query(this::detail).optional();
    }

    private LlmCallSummary summary(ResultSet rs, int row) throws SQLException {
        return new LlmCallSummary(rs.getObject("id", UUID.class), instant(rs, "started_at"), rs.getString("purpose"),
                rs.getString("role"), rs.getString("mode"), rs.getString("prompt_id"), integer(rs, "prompt_version"),
                rs.getString("vendor_requested"), rs.getString("model_requested"), rs.getString("vendor"),
                rs.getString("model"), !rs.getString("vendor_requested").equals(rs.getString("vendor")),
                rs.getString("status"), integer(rs, "input_tokens"), integer(rs, "output_tokens"),
                longValue(rs, "latency_ms"), rs.getObject("trace_id", UUID.class),
                rs.getObject("book_id", UUID.class), rs.getString("error"));
    }

    private LlmCallDetail detail(ResultSet rs, int row) throws SQLException {
        return new LlmCallDetail(rs.getObject("id", UUID.class), instant(rs, "started_at"), instant(rs, "finished_at"),
                rs.getString("purpose"), rs.getString("role"), rs.getString("mode"), rs.getString("prompt_id"),
                integer(rs, "prompt_version"), rs.getObject("prompt_revision_id", UUID.class),
                rs.getString("vendor_requested"), rs.getString("model_requested"), rs.getString("vendor"),
                rs.getString("model"), !rs.getString("vendor_requested").equals(rs.getString("vendor")),
                rs.getString("status"), rs.getString("error"), integer(rs, "input_tokens"),
                integer(rs, "output_tokens"), integer(rs, "cache_read_tokens"), integer(rs, "cache_write_tokens"),
                integer(rs, "reasoning_tokens"), longValue(rs, "latency_ms"), rs.getObject("trace_id", UUID.class),
                rs.getObject("parent_call_id", UUID.class), rs.getObject("book_id", UUID.class),
                rs.getObject("conversation_id", UUID.class), rs.getObject("message_id", UUID.class),
                rs.getObject("model_batch_id", UUID.class), rs.getString("batch_custom_id"),
                parse(rs.getString("parameters")), parse(rs.getString("request")), parse(rs.getString("response")),
                parse(rs.getString("result")), rs.getString("response_text"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parse(String jsonText) {
        return jsonText == null ? null : json.readValue(jsonText, Map.class);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Long longValue(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
