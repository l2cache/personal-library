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

    /**
     * The status of the books as the book table has it (the source of truth: the grid card is a read model that may
     * lag), for a reader that must say why a book cannot be used. A book that does not exist has no entry.
     */
    public java.util.Map<UUID, IndexingStatus> statuses(java.util.Collection<UUID> bookIds) {
        java.util.Map<UUID, IndexingStatus> result = new java.util.HashMap<>();
        if (bookIds.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT id, indexing_status FROM book WHERE id = ANY (SELECT unnest(CAST(:ids AS uuid[])))")
                .param("ids", SqlArrays.uuids(bookIds)).query((rs, n) -> {
                    result.put(rs.getObject(1, UUID.class), IndexingStatus.valueOf(rs.getString(2)));
                    return 0;
                }).list();
        return result;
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
     * Records how the owner wants the book indexed from now on ({@code SYNC} or {@code BATCH}). Like the status it is a
     * plain statement that does not touch the book's version; the grid card is refreshed when the mode changed.
     */
    @Transactional
    public void setIndexingMode(BookId id, IndexingMode mode) {
        int changed = jdbc.sql("""
                UPDATE book SET indexing_mode = :mode WHERE id = :id AND indexing_mode <> :mode""")
                .param("mode", mode.name()).param("id", id.value()).update();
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
        setQuestionReadiness(id, spaceKey, readyAt, false);
    }

    /** As above; {@code empty} says that the book has no passage to index (see {@link QuestionReadiness#empty()}). */
    @Transactional
    public void setQuestionReadiness(BookId id, String spaceKey, java.time.Instant readyAt, boolean empty) {
        if (spaceKey == null) {
            // a book that cannot be asked questions any more (its text or its vectors are being made again) is not
            // ready for discovery either: discovery is computed from the same chunks
            setDiscoveryReadiness(id, null, 0, null, 0, 0, 0);
            int removed = jdbc.sql("DELETE FROM book_question_readiness WHERE book_id = :id")
                    .param("id", id.value()).update();
            if (removed > 0) {
                jdbc.sql("UPDATE book_card SET questions_ready_at = NULL, questions_space = NULL, questions_empty = false WHERE book_id = :id")
                        .param("id", id.value()).update();
            }
            return;
        }
        int changed = jdbc.sql("""
                INSERT INTO book_question_readiness (book_id, space_key, ready_at, empty)
                VALUES (:id, :space, :at, :empty)
                ON CONFLICT (book_id) DO UPDATE SET space_key = EXCLUDED.space_key, ready_at = EXCLUDED.ready_at,
                    empty = EXCLUDED.empty
                WHERE book_question_readiness.space_key <> EXCLUDED.space_key
                   OR book_question_readiness.empty <> EXCLUDED.empty""")
                .param("id", id.value()).param("space", spaceKey).param("empty", empty)
                .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
        if (changed > 0) {
            jdbc.sql("""
                    UPDATE book_card SET questions_ready_at = :at, questions_space = :space, questions_empty = :empty
                    WHERE book_id = :id""")
                    .param("id", id.value()).param("space", spaceKey).param("empty", empty)
                    .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
        }
    }

    /**
     * Records that the book is ready for discovery: its concepts, references and overlaps are computed on the text of
     * {@code textGeneration}, in the embedding space {@code spaceKey}; a null key records that it is not (yet, or any
     * more). {@code gaps} is the number of parts of the book that could not be read and {@code skipped} the number left
     * unread because the book has more than the extraction reads, of {@code parts} (the book is ready with that much of it
     * missing). The grid card follows in the same transaction.
     */
    @Transactional
    public void setDiscoveryReadiness(BookId id, String spaceKey, long textGeneration, java.time.Instant readyAt,
            int gaps, int skipped, int parts) {
        if (spaceKey == null) {
            int removed = jdbc.sql("DELETE FROM book_discovery_readiness WHERE book_id = :id")
                    .param("id", id.value()).update();
            if (removed > 0) {
                jdbc.sql("UPDATE book_card SET discovery_ready_at = NULL WHERE book_id = :id")
                        .param("id", id.value()).update();
            }
            return;
        }
        jdbc.sql("""
                INSERT INTO book_discovery_readiness (book_id, space_key, text_generation, ready_at, gaps, skipped,
                    parts)
                VALUES (:id, :space, :generation, :at, :gaps, :skipped, :parts)
                ON CONFLICT (book_id) DO UPDATE SET space_key = EXCLUDED.space_key,
                    text_generation = EXCLUDED.text_generation, ready_at = EXCLUDED.ready_at, gaps = EXCLUDED.gaps,
                    skipped = EXCLUDED.skipped, parts = EXCLUDED.parts""")
                .param("id", id.value()).param("space", spaceKey).param("generation", textGeneration)
                .param("gaps", gaps).param("skipped", skipped).param("parts", parts)
                .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
        jdbc.sql("UPDATE book_card SET discovery_ready_at = :at WHERE book_id = :id").param("id", id.value())
                .param("at", java.sql.Timestamp.from(readyAt), java.sql.Types.TIMESTAMP).update();
    }

    /**
     * Records on the grid card that the book waits for a vendor batch: when it was submitted (null while unconfirmed)
     * and how many of its requests are answered; null {@code requests} clears the hint. Nothing is written, and no
     * event is published, when the card already says so.
     */
    @Transactional
    public void setBatchHint(BookId id, java.time.Instant submittedAt, Integer done, Integer requests) {
        jdbc.sql("""
                UPDATE book_card SET batch_submitted_at = :at, batch_done = :done, batch_requests = :requests
                WHERE book_id = :id AND (batch_submitted_at IS DISTINCT FROM :at OR batch_done IS DISTINCT FROM :done
                                         OR batch_requests IS DISTINCT FROM :requests)""")
                .param("id", id.value()).param("at", submittedAt == null ? null : java.sql.Timestamp.from(submittedAt),
                        java.sql.Types.TIMESTAMP)
                .param("done", done, java.sql.Types.INTEGER).param("requests", requests, java.sql.Types.INTEGER).update();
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
