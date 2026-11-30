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
 * contribute ({@link BookCardFacets}) are never in the update list; when the card is <em>created</em> it publishes
 * {@link BookCardRefreshed} so that those modules fill them in. A rewrite of an existing card (every
 * {@link BookMetadataChanged}, for example an indexing status change) cannot change facets and publishes nothing.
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
        boolean created = jdbc.sql("""
                INSERT INTO book_card (book_id, title, subtitle, authors, author_ids, original_filename, page_count,
                                       status, identification_state, has_cover, language, published_year,
                                       title_search, authors_search, search_tsv, symbol_terms,
                                       catalog_ready_at, created_at, questions_ready_at, questions_space,
                                       questions_empty, discovery_ready_at)
                SELECT b.id, b.title, b.subtitle, au.names, au.ids, b.original_filename, b.page_count,
                       b.indexing_status, b.identification_state,
                       EXISTS (SELECT 1 FROM book_image i WHERE i.book_id = b.id AND i.kind = 'COVER'),
                       b.language, b.published_year,
                       lower(unaccent(b.title)), lower(unaccent(array_to_string(au.names, ' '))),
                       setweight(to_tsvector('simple', unaccent(b.title)), 'A')
                       || setweight(to_tsvector('simple', unaccent(array_to_string(au.names, ' '))), 'B')
                       || setweight(to_tsvector('simple', unaccent(coalesce(b.subtitle, ''))), 'C'),
                       book_card_symbol_terms(b.title || ' ' || coalesce(b.subtitle, '') || ' '
                                              || array_to_string(au.names, ' ')),
                       b.catalog_ready_at, b.created_at, q.ready_at, q.space_key,
                       coalesce(q.empty, false), d.ready_at
                FROM book b
                LEFT JOIN book_question_readiness q ON q.book_id = b.id
                LEFT JOIN book_discovery_readiness d ON d.book_id = b.id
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
                    search_tsv = EXCLUDED.search_tsv, symbol_terms = EXCLUDED.symbol_terms,
                    catalog_ready_at = EXCLUDED.catalog_ready_at,
                    questions_ready_at = EXCLUDED.questions_ready_at, questions_space = EXCLUDED.questions_space,
                    questions_empty = EXCLUDED.questions_empty, discovery_ready_at = EXCLUDED.discovery_ready_at
                RETURNING (xmax = 0) AS created""")
                .param("id", event.bookId().value()).query(Boolean.class).optional().orElse(false);
        if (created) {
            events.publishEvent(new BookCardRefreshed(event.bookId()));
        }
    }
}
