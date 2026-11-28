package com.personallibrary.catalog;

import java.util.Set;
import java.util.UUID;

import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The part of a {@code book_card} that other modules contribute: owner state (favourite, reading status) and the
 * assignments (tags, categories) that {@link CatalogCriteria} filters by. The catalog owns the table; a module that
 * changes its facets calls {@link #write} in the transaction of the change, and again when the card is (re)created
 * ({@link BookCardRefreshed}). A book without a card yet is ignored: it is not listed.
 *
 * @param tagIds      the book's tags that the owner has not rejected
 * @param categoryIds the book's categories together with all their ancestors, so a filter by a category finds the
 *                    books of its subcategories
 */
@Component
public class BookCardFacets {

    public record Facets(boolean favorite, ReadingStatus readingStatus, Set<UUID> tagIds, Set<UUID> categoryIds) {

        public static final Facets NONE = new Facets(false, ReadingStatus.UNREAD, Set.of(), Set.of());
    }

    private final JdbcClient jdbc;

    public BookCardFacets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void write(BookId bookId, Facets facets) {
        jdbc.sql("""
                UPDATE book_card SET favorite = :favorite, reading_status = :status,
                    tag_ids = CAST(:tags AS uuid[]), category_ids = CAST(:categories AS uuid[])
                WHERE book_id = :id""")
                .param("favorite", facets.favorite()).param("status", facets.readingStatus().name())
                .param("tags", SqlArrays.uuids(facets.tagIds()))
                .param("categories", SqlArrays.uuids(facets.categoryIds()))
                .param("id", bookId.value()).update();
    }
}
