package com.personallibrary.processing.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The stored answer of a model call made by a stage ({@code stage_model_result}), with a hash of what the call was
 * given. A stage asks {@link #find} before it calls the model and writes the answer through its fenced context right
 * after the call: a run that repeats (a retry, a crash after the call, a stage that runs again) reuses the answer when
 * the input is unchanged and pays only when the prompt revision or the text is different.
 */
@Component
class StageResults {

    /** @param callId the {@code llm_call} row that produced the answer; null when it is not known */
    record Stored(String inputHash, String json, UUID callId) {
    }

    private final JdbcTemplate jdbc;

    StageResults(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The stored answer when it was made for exactly this input. */
    Optional<Stored> find(BookId bookId, StageKey stage, String purpose, String inputHash) {
        List<Stored> rows = jdbc.query("""
                SELECT input_hash, result::text, llm_call_id FROM stage_model_result
                WHERE book_id = ? AND stage = ? AND purpose = ? AND input_hash = ?""",
                (rs, n) -> new Stored(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)),
                bookId.value(), stage.value(), purpose, inputHash);
        return rows.stream().findFirst();
    }

    /** The stored answer whatever input it was made for: what a later stage consumes. */
    Optional<Stored> latest(BookId bookId, StageKey stage, String purpose) {
        List<Stored> rows = jdbc.query("""
                SELECT input_hash, result::text, llm_call_id FROM stage_model_result
                WHERE book_id = ? AND stage = ? AND purpose = ?""",
                (rs, n) -> new Stored(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)),
                bookId.value(), stage.value(), purpose);
        return rows.stream().findFirst();
    }

    /** Writes the answer through the template of a fenced transaction. */
    static void save(JdbcTemplate t, BookId bookId, StageKey stage, String purpose, String inputHash, String json,
            UUID callId) {
        t.update("""
                INSERT INTO stage_model_result (book_id, stage, purpose, input_hash, result, llm_call_id)
                VALUES (?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (book_id, stage, purpose) DO UPDATE SET input_hash = EXCLUDED.input_hash,
                    result = EXCLUDED.result, llm_call_id = EXCLUDED.llm_call_id, created_at = now()""",
                bookId.value(), stage.value(), purpose, inputHash, json, callId);
    }

    /** Removes every stored answer of a stage of the book (a stage that no longer applies must leave none behind). */
    static void clear(JdbcTemplate t, BookId bookId, StageKey stage) {
        t.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = ?", bookId.value(), stage.value());
    }

    /** Removes the stored answer of one purpose of a stage of the book. */
    static void clear(JdbcTemplate t, BookId bookId, StageKey stage, String purpose) {
        t.update("DELETE FROM stage_model_result WHERE book_id = ? AND stage = ? AND purpose = ?", bookId.value(),
                stage.value(), purpose);
    }

    /** SHA-256 of the parts, separated so that no two different lists give the same hash. */
    static String hash(String... parts) {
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
