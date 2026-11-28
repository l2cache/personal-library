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
