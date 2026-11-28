package com.personallibrary.processing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The stored answers of the model calls a stage makes ({@code stage_model_result}: per book, stage and purpose the
 * answer and a hash of what the call was given). A stage asks {@link #find} before it calls a model and writes the
 * answer through its fenced context ({@link #save}) right after the call, so that a run that repeats with the same
 * input pays nothing. This is the port of the stages that live outside this module; the stages of {@code processing}
 * reach the same rows through the package-private {@code StageResults}, which delegates here.
 */
@Service
public class StageMemo {

    /** @param callId the {@code llm_call} row that produced the answer; null when it is not known */
    public record Stored(String inputHash, String json, UUID callId) {
    }

    private final JdbcTemplate jdbc;

    StageMemo(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The stored answer when it was made for exactly this input. */
    public Optional<Stored> find(BookId bookId, StageKey stage, String purpose, String inputHash) {
        List<Stored> rows = jdbc.query("""
                SELECT input_hash, result::text, llm_call_id FROM stage_model_result
                WHERE book_id = ? AND stage = ? AND purpose = ? AND input_hash = ?""",
                (rs, n) -> new Stored(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)),
                bookId.value(), stage.value(), purpose, inputHash);
        return rows.stream().findFirst();
    }

    /** When the stored answer of a purpose was written. */
    public Optional<java.time.Instant> createdAt(BookId bookId, StageKey stage, String purpose) {
        return jdbc.query("SELECT created_at FROM stage_model_result WHERE book_id = ? AND stage = ? AND purpose = ?",
                (rs, n) -> rs.getTimestamp(1).toInstant(), bookId.value(), stage.value(), purpose).stream().findFirst();
    }

    /** Records that something happened now (a row without an answer, only its time matters). */
    public void markNow(BookId bookId, StageKey stage, String purpose) {
        jdbc.update("""
                INSERT INTO stage_model_result (book_id, stage, purpose, input_hash, result)
                VALUES (?, ?, ?, 'mark', '{}'::jsonb)
                ON CONFLICT (book_id, stage, purpose) DO UPDATE SET created_at = now()""",
                bookId.value(), stage.value(), purpose);
    }

    /** The stored answer whatever input it was made for. */
    public Optional<Stored> latest(BookId bookId, StageKey stage, String purpose) {
        List<Stored> rows = jdbc.query("""
                SELECT input_hash, result::text, llm_call_id FROM stage_model_result
                WHERE book_id = ? AND stage = ? AND purpose = ?""",
                (rs, n) -> new Stored(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)),
                bookId.value(), stage.value(), purpose);
        return rows.stream().findFirst();
    }

    /** Writes the answer through the template of a fenced transaction. */
    public static void save(JdbcTemplate t, BookId bookId, StageKey stage, String purpose, String inputHash,
            String json, UUID callId) {
        t.update("""
                INSERT INTO stage_model_result (book_id, stage, purpose, input_hash, result, llm_call_id)
                VALUES (?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (book_id, stage, purpose) DO UPDATE SET input_hash = EXCLUDED.input_hash,
                    result = EXCLUDED.result, llm_call_id = EXCLUDED.llm_call_id, created_at = now()""",
                bookId.value(), stage.value(), purpose, inputHash, json, callId);
    }

    /** Removes every stored answer of a stage of the book. */
    public static void clear(JdbcTemplate t, BookId bookId, StageKey stage) {
        t.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = ?", bookId.value(), stage.value());
    }

    /** Removes every stored answer of a stage of the book except those of the {@code keep} purposes. */
    public static void clearExcept(JdbcTemplate t, BookId bookId, StageKey stage, java.util.Collection<String> keep) {
        if (keep.isEmpty()) {
            clear(t, bookId, stage);
            return;
        }
        t.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = ? AND NOT (purpose = ANY (?))",
                ps -> {
                    ps.setObject(1, bookId.value());
                    ps.setString(2, stage.value());
                    ps.setArray(3, ps.getConnection().createArrayOf("text", keep.toArray()));
                });
    }

    /** Removes the stored answer of one purpose of a stage of the book. */
    public static void clear(JdbcTemplate t, BookId bookId, StageKey stage, String purpose) {
        t.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = ? AND purpose = ?", bookId.value(),
                stage.value(), purpose);
    }

    /** SHA-256 of the parts, separated so that no two different lists give the same hash. */
    public static String hash(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = (part == null ? "" : part).getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) ':');
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
