package com.personallibrary.processing;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What is indexed of a book: its chunks and, per embedding space, how many of them are embedded. A book is
 * <em>ready for questions in a space</em> when every chunk of it is embedded there (and it has chunks); a book that
 * is re-chunked is not ready again until the new chunks are embedded, so a reader of this port never sees a book
 * that is half indexed as ready.
 */
@Service
public class BookIndex {

    /** @param readyAt null while chunks of the book lack their vector in the space */
    public record SpaceState(EmbeddingSpace space, int embeddedChunks, int totalChunks, Instant readyAt) {

        public boolean ready() {
            return readyAt != null;
        }
    }

    /** The chunks of a book and where they are embedded; the active space comes first. */
    public record Summary(int chunks, long tokens, Instant builtAt, List<SpaceState> spaces) {
    }

    private final JdbcClient jdbc;
    private final BookService books;

    BookIndex(JdbcClient jdbc, BookService books) {
        this.jdbc = jdbc;
        this.books = books;
    }

    /**
     * @return empty until the chunks of the book exist
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<Summary> summary(BookId bookId) {
        books.get(bookId);
        return jdbc.sql("SELECT chunk_count, token_count, built_at FROM chunk_set WHERE book_id = :id")
                .param("id", bookId.value())
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getLong(2), rs.getTimestamp(3).toInstant()})
                .optional().map(head -> new Summary((Integer) head[0], (Long) head[1], (Instant) head[2],
                        spaces(bookId)));
    }

    private List<SpaceState> spaces(BookId bookId) {
        return jdbc.sql("""
                SELECT s.id, s.key, s.vendor, s.model, s.dimensions, s.status, coalesce(b.embedded_chunks, 0),
                       coalesce(b.total_chunks, 0), b.ready_at
                FROM embedding_space s LEFT JOIN book_embedding_state b ON b.space_id = s.id AND b.book_id = :id
                ORDER BY (s.status = 'ACTIVE') DESC, s.id""").param("id", bookId.value())
                .query((rs, n) -> {
                    Timestamp at = rs.getTimestamp(9);
                    return new SpaceState(new EmbeddingSpace(rs.getInt(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getInt(5), "ACTIVE".equals(rs.getString(6))), rs.getInt(7),
                            rs.getInt(8), at == null ? null : at.toInstant());
                }).list();
    }

    /** Whether every chunk of the book is embedded in the space. */
    public boolean readyForQuestions(BookId bookId, String spaceKey) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                               WHERE b.book_id = :id AND s.key = :key AND b.ready_at IS NOT NULL)""")
                .param("id", bookId.value()).param("key", spaceKey).query(Boolean.class).single();
    }

    /** The books that are ready for questions in the space. */
    public List<UUID> readyBooks(String spaceKey) {
        return jdbc.sql("""
                SELECT b.book_id FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                WHERE s.key = :key AND b.ready_at IS NOT NULL ORDER BY b.ready_at""")
                .param("key", spaceKey).query(UUID.class).list();
    }
}
