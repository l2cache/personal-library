package com.personallibrary.catalog;

import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.BookId;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How far indexing of a book has come, written by the processing pipeline. The status is derived data (aggregated from
 * the processing jobs), so it is updated with a plain statement that neither touches the book's version nor competes
 * with a metadata correction; the catalog grid is refreshed through {@link BookMetadataChanged}.
 */
@Service
public class IndexingProgress {

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    IndexingProgress(JdbcClient jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    /** Sets the status; the grid card is refreshed in the same transaction when it changed. */
    @Transactional
    public void setStatus(BookId id, IndexingStatus status) {
        int changed = jdbc.sql("""
                UPDATE book SET indexing_status = :status
                WHERE id = :id AND indexing_status <> :status""")
                .param("status", status.name()).param("id", id.value()).update();
        if (changed > 0) {
            events.publishEvent(new BookMetadataChanged(id));
        }
    }

    /**
     * Records that the book can be used for questions in the embedding space {@code spaceKey} (every chunk of it is
     * embedded there), or, with a null key, that it cannot (yet, or any more). The grid card follows in the same
     * transaction. Nothing is written when the state is unchanged, so a stage may call it every time it finishes.
     */
    @Transactional
    public void setQuestionReadiness(BookId id, String spaceKey, java.time.Instant readyAt) {
        if (spaceKey == null) {
            int removed = jdbc.sql("DELETE FROM book_question_readiness WHERE book_id = :id")
                    .param("id", id.value()).update();
            if (removed > 0) {
                jdbc.sql("UPDATE book_card SET questions_ready_at = NULL, questions_space = NULL WHERE book_id = :id")
                        .param("id", id.value()).update();
            }
            return;
        }
        int changed = jdbc.sql("""
                INSERT INTO book_question_readiness (book_id, space_key, ready_at) VALUES (:id, :space, :at)
                ON CONFLICT (book_id) DO UPDATE SET space_key = EXCLUDED.space_key, ready_at = EXCLUDED.ready_at
                WHERE book_question_readiness.space_key <> EXCLUDED.space_key""")
                .param("id", id.value()).param("space", spaceKey)
                .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
        if (changed > 0) {
            jdbc.sql("""
                    UPDATE book_card SET questions_ready_at = :at, questions_space = :space WHERE book_id = :id""")
                    .param("id", id.value()).param("space", spaceKey)
                    .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
        }
    }

    /** The books that are catalog-ready, oldest first. */
    public List<CatalogedBook> catalogReadyBooks() {
        return jdbc.sql("SELECT id, indexing_mode FROM book WHERE catalog_ready_at IS NOT NULL ORDER BY created_at, id")
                .query((rs, n) -> new CatalogedBook(new BookId(rs.getObject("id", UUID.class)),
                        IndexingMode.valueOf(rs.getString("indexing_mode"))))
                .list();
    }

    /** A catalog-ready book and its indexing plan. */
    public record CatalogedBook(BookId bookId, IndexingMode indexingMode) {
    }
}
