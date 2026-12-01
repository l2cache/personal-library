package com.personallibrary.processing.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code book_embedding_state}: how many chunks of a book are embedded in each space, and the readiness that follows.
 * A book is ready for questions in a space when every one of its chunks is embedded there and there is at least one
 * chunk; the catalog is told about the active space's readiness ({@link IndexingProgress}).
 */
@Component
class EmbeddingStates {

    /** One space's progress for a book. */
    record State(EmbeddingSpace space, int embedded, int total, Instant readyAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(EmbeddingStates.class);

    private final IndexingProgress catalog;

    EmbeddingStates(IndexingProgress catalog) {
        this.catalog = catalog;
    }

    /**
     * Counts the embeddings of the book's current chunks in every space, stores the counts and sets or clears
     * {@code ready_at} accordingly (a ready space stays ready at its old time while it stays complete), and tells the
     * catalog whether the book is ready in the active space. The active space is read here, in the caller's
     * transaction: storing vectors of the space a switch is filling only changes that space's counts, and a swap that
     * happened meanwhile is followed. Call it inside the transaction that changed the chunks or their embeddings.
     */
    void refresh(JdbcTemplate t, BookId bookId) {
        t.update("""
                INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at,
                                                  updated_at)
                SELECT ?, s.id, coalesce(e.n, 0), tot.n,
                       CASE WHEN coalesce(e.n, 0) = tot.n AND tot.n > 0 THEN now() END, now()
                FROM embedding_space s
                CROSS JOIN (SELECT count(*)::int AS n FROM chunk WHERE book_id = ?) tot
                LEFT JOIN (SELECT ce.space_id, count(*)::int AS n
                           FROM chunk_embedding ce JOIN chunk c ON c.id = ce.chunk_id
                           WHERE c.book_id = ? GROUP BY ce.space_id) e ON e.space_id = s.id
                ON CONFLICT (book_id, space_id) DO UPDATE SET embedded_chunks = EXCLUDED.embedded_chunks,
                    total_chunks = EXCLUDED.total_chunks,
                    ready_at = CASE WHEN EXCLUDED.ready_at IS NULL THEN NULL
                                    ELSE coalesce(book_embedding_state.ready_at, EXCLUDED.ready_at) END,
                    updated_at = now()""", bookId.value(), bookId.value(), bookId.value());
        activeSpace(t).ifPresent(active -> publish(t, bookId, active));
    }

    /**
     * The active space, its row read {@code FOR SHARE}: a swap's {@code UPDATE} of that row waits until this
     * transaction ends, so a store of vectors that ran against the old active space publishes before the swap
     * publishes the new one (lock order: a store holds its job row, then this row; a swap holds the advisory lock, then
     * this row; neither waits for the other's first lock, so they cannot deadlock). When a swap committed while this
     * statement waited, the row no longer matches and the read is repeated, which then sees the new active space.
     */
    private Optional<EmbeddingSpace> activeSpace(JdbcTemplate t) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Optional<EmbeddingSpace> active = t.query("""
                    SELECT id, key, vendor, model, dimensions FROM embedding_space WHERE status = 'ACTIVE' FOR SHARE""",
                    (rs, n) -> new EmbeddingSpace(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getInt(5), true)).stream().findFirst();
            if (active.isPresent()) {
                return active;
            }
        }
        log.warn("No ACTIVE embedding space after two reads: the catalog readiness was not published");
        return Optional.empty();
    }

    /** Sets the catalog's readiness of the book from its state in the active space. */
    void publish(JdbcTemplate t, BookId bookId, EmbeddingSpace active) {
        Optional<Instant> ready = t.query("""
                SELECT ready_at FROM book_embedding_state WHERE book_id = ? AND space_id = ?""",
                (rs, n) -> {
                    Timestamp at = rs.getTimestamp(1);
                    return at == null ? null : at.toInstant();
                }, bookId.value(), active.id()).stream().filter(java.util.Objects::nonNull).findFirst();
        // A book that has a chunk set without a single chunk has nothing to embed: that is its final state, not a wait.
        boolean empty = ready.isEmpty() && Boolean.TRUE.equals(t.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM chunk_set WHERE book_id = ? AND chunk_count = 0)", Boolean.class,
                bookId.value()));
        if (empty) {
            catalog.setQuestionReadiness(bookId, active.key(), java.time.Instant.now(), true);
        } else {
            catalog.setQuestionReadiness(bookId, ready.isPresent() ? active.key() : null, ready.orElse(null), false);
        }
    }

    /** The state of the book in every registered space, the active one first. */
    List<State> states(JdbcTemplate t, BookId bookId) {
        return t.query("""
                SELECT s.id, s.key, s.vendor, s.model, s.dimensions, s.status, coalesce(b.embedded_chunks, 0),
                       coalesce(b.total_chunks, 0), b.ready_at
                FROM embedding_space s LEFT JOIN book_embedding_state b ON b.space_id = s.id AND b.book_id = ?
                ORDER BY (s.status = 'ACTIVE') DESC, s.id""", (rs, n) -> {
            Timestamp at = rs.getTimestamp(9);
            return new State(new EmbeddingSpace(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getInt(5), "ACTIVE".equals(rs.getString(6))), rs.getInt(7), rs.getInt(8),
                    at == null ? null : at.toInstant());
        }, bookId.value());
    }
}
