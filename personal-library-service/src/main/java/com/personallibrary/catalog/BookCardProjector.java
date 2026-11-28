package com.personallibrary.catalog;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Keeps the {@code book_card} table (the catalog grid's read model and the target of {@link CatalogSearch}) current.
 * It reacts to {@link BookMetadataChanged} synchronously, so the card is written in the transaction that changed the
 * book and a reader never sees a book without its card or a card of a book that is not catalog-ready.
 *
 * <p>The projector writes the columns derived from the catalog's own data, including the search columns
 * ({@code title_search}, {@code authors_search} unaccented and lower case for trigram matching and ordering,
 * {@code search_tsv} with the {@code simple} configuration so any language is searchable). The facets other modules
 * contribute ({@link BookCardFacets}) are left alone on update; afterwards it publishes {@link BookCardRefreshed} so
 * that those modules fill them in.
 */
@Component
class BookCardProjector {

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    BookCardProjector(JdbcClient jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    @EventListener
    void on(BookMetadataChanged event) {
        int written = jdbc.sql("""
                INSERT INTO book_card (book_id, title, subtitle, authors, author_ids, original_filename, page_count,
                                       status, identification_state, has_cover, language, published_year,
                                       title_search, authors_search, search_tsv, catalog_ready_at, created_at)
                SELECT b.id, b.title, b.subtitle, au.names, au.ids, b.original_filename, b.page_count,
                       b.indexing_status, b.identification_state,
                       EXISTS (SELECT 1 FROM book_image i WHERE i.book_id = b.id AND i.kind = 'COVER'),
                       b.language, b.published_year,
                       lower(unaccent(b.title)), lower(unaccent(array_to_string(au.names, ' '))),
                       setweight(to_tsvector('simple', unaccent(b.title)), 'A')
                       || setweight(to_tsvector('simple', unaccent(array_to_string(au.names, ' '))), 'B')
                       || setweight(to_tsvector('simple', unaccent(coalesce(b.subtitle, ''))), 'C'),
                       b.catalog_ready_at, b.created_at
                FROM book b
                CROSS JOIN LATERAL (
                    SELECT coalesce(array_agg(a.display_name ORDER BY ba.ordinal), ARRAY[]::text[]) AS names,
                           coalesce(array_agg(a.id ORDER BY ba.ordinal), ARRAY[]::uuid[]) AS ids
                    FROM book_author ba JOIN author a ON a.id = ba.author_id
                    WHERE ba.book_id = b.id) au
                WHERE b.id = :id AND b.catalog_ready_at IS NOT NULL
                ON CONFLICT (book_id) DO UPDATE SET
                    title = EXCLUDED.title, subtitle = EXCLUDED.subtitle, authors = EXCLUDED.authors,
                    author_ids = EXCLUDED.author_ids, status = EXCLUDED.status,
                    identification_state = EXCLUDED.identification_state, has_cover = EXCLUDED.has_cover,
                    language = EXCLUDED.language, published_year = EXCLUDED.published_year,
                    title_search = EXCLUDED.title_search, authors_search = EXCLUDED.authors_search,
                    search_tsv = EXCLUDED.search_tsv, catalog_ready_at = EXCLUDED.catalog_ready_at""")
                .param("id", event.bookId().value()).update();
        if (written > 0) {
            events.publishEvent(new BookCardRefreshed(event.bookId()));
        }
    }
}
