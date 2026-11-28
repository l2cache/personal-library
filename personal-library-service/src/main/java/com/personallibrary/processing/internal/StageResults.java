package com.personallibrary.processing.internal;

import java.util.Optional;
import java.util.UUID;

import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The stored answer of a model call made by a stage ({@code stage_model_result}), with a hash of what the call was
 * given. A stage asks {@link #find} before it calls the model and writes the answer through its fenced context right
 * after the call: a run that repeats (a retry, a crash after the call, a stage that runs again) reuses the answer when
 * the input is unchanged and pays only when the prompt revision or the text is different. The SQL is in
 * {@link StageMemo}, which stages of other modules use too.
 */
@Component
class StageResults {

    /** @param callId the {@code llm_call} row that produced the answer; null when it is not known */
    record Stored(String inputHash, String json, UUID callId) {
    }

    private final StageMemo memo;

    StageResults(StageMemo memo) {
        this.memo = memo;
    }

    /** The stored answer when it was made for exactly this input. */
    Optional<Stored> find(BookId bookId, StageKey stage, String purpose, String inputHash) {
        return memo.find(bookId, stage, purpose, inputHash).map(StageResults::stored);
    }

    /** The stored answer whatever input it was made for: what a later stage consumes. */
    Optional<Stored> latest(BookId bookId, StageKey stage, String purpose) {
        return memo.latest(bookId, stage, purpose).map(StageResults::stored);
    }

    private static Stored stored(StageMemo.Stored s) {
        return new Stored(s.inputHash(), s.json(), s.callId());
    }

    /** Writes the answer through the template of a fenced transaction. */
    static void save(JdbcTemplate t, BookId bookId, StageKey stage, String purpose, String inputHash, String json,
            UUID callId) {
        StageMemo.save(t, bookId, stage, purpose, inputHash, json, callId);
    }

    /** Removes every stored answer of a stage of the book (a stage that no longer applies must leave none behind). */
    static void clear(JdbcTemplate t, BookId bookId, StageKey stage) {
        StageMemo.clear(t, bookId, stage);
    }

    /** Removes the stored answer of one purpose of a stage of the book. */
    static void clear(JdbcTemplate t, BookId bookId, StageKey stage, String purpose) {
        StageMemo.clear(t, bookId, stage, purpose);
    }

    /** SHA-256 of the parts, separated so that no two different lists give the same hash. */
    static String hash(String... parts) {
        return StageMemo.hash(parts);
    }
}
