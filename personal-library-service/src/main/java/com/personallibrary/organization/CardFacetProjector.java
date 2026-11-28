package com.personallibrary.organization;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookCardFacets;
import com.personallibrary.catalog.BookCardFacets.Facets;
import com.personallibrary.catalog.BookCardRefreshed;
import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.shared.BookId;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes the organization facets of {@code book_card} (favourite, reading status, tags, categories with their
 * ancestors). Every change to those must call {@link #refresh} in its own transaction; the catalog's
 * {@link BookCardRefreshed} covers a card that is created or rewritten afterwards.
 */
@Component
class CardFacetProjector {

    private final JdbcClient jdbc;
    private final BookCardFacets cards;

    CardFacetProjector(JdbcClient jdbc, BookCardFacets cards) {
        this.jdbc = jdbc;
        this.cards = cards;
    }

    @EventListener
    void on(BookCardRefreshed event) {
        refresh(event.bookId().value());
    }

    void refresh(Collection<UUID> bookIds) {
        bookIds.forEach(this::refresh);
    }

    void refresh(UUID bookId) {
        boolean favorite = false;
        ReadingStatus status = ReadingStatus.UNREAD;
        var state = jdbc.sql("SELECT favorite, reading_status FROM reading_state WHERE book_id = :id")
                .param("id", bookId)
                .query((rs, row) -> new Object[] {rs.getBoolean(1), ReadingStatus.valueOf(rs.getString(2))})
                .optional();
        if (state.isPresent()) {
            favorite = (Boolean) state.get()[0];
            status = (ReadingStatus) state.get()[1];
        }
        Set<UUID> tags = new HashSet<>(jdbc.sql(
                "SELECT DISTINCT tag_id FROM book_tag WHERE book_id = :id AND NOT rejected_by_user")
                .param("id", bookId).query(UUID.class).list());
        Set<UUID> categories = new HashSet<>(jdbc.sql("""
                SELECT bc.category_id FROM book_category bc WHERE bc.book_id = :id
                UNION
                SELECT c.parent_id FROM book_category bc JOIN category c ON c.id = bc.category_id
                WHERE bc.book_id = :id AND c.parent_id IS NOT NULL""")
                .param("id", bookId).query(UUID.class).list());
        cards.write(new BookId(bookId), new Facets(favorite, status, tags, categories));
    }
}
