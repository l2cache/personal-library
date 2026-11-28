package com.personallibrary.catalog;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Keeps the {@code book_card} table (the catalog grid's read model) current. It reacts to
 * {@link BookMetadataChanged} synchronously, so the card is written in the transaction that changed the book and a
 * reader never sees a book without its card or a card of a book that is not catalog-ready.
 */
@Component
class BookCardProjector {

    private final JdbcClient jdbc;

    BookCardProjector(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener
    void on(BookMetadataChanged event) {
        jdbc.sql("""
                INSERT INTO book_card (book_id, title, authors, original_filename, page_count, status,
                                       identification_state, has_cover, catalog_ready_at, created_at)
                SELECT b.id, b.title,
                       coalesce((SELECT array_agg(a.display_name ORDER BY ba.ordinal)
                                 FROM book_author ba JOIN author a ON a.id = ba.author_id
                                 WHERE ba.book_id = b.id), ARRAY[]::text[]),
                       b.original_filename, b.page_count, b.indexing_status, b.identification_state,
                       EXISTS (SELECT 1 FROM book_image i WHERE i.book_id = b.id AND i.kind = 'COVER'),
                       b.catalog_ready_at, b.created_at
                FROM book b
                WHERE b.id = :id AND b.catalog_ready_at IS NOT NULL
                ON CONFLICT (book_id) DO UPDATE SET
                    title = EXCLUDED.title, authors = EXCLUDED.authors, status = EXCLUDED.status,
                    identification_state = EXCLUDED.identification_state, has_cover = EXCLUDED.has_cover,
                    catalog_ready_at = EXCLUDED.catalog_ready_at""")
                .param("id", event.bookId().value()).update();
    }
}
