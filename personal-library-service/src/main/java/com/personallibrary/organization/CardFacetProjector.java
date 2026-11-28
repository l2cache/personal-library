package com.personallibrary.organization;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the organization facets of {@code book_card} (favourite, reading status, tags, categories with their
 * ancestors) from their sources: {@code reading_state}, {@code book_tag} and {@code book_category}. Rejected tags and
 * categories are not facets. Every change to a source must call {@link #refresh} in its own transaction; the
 * catalog's {@link BookCardRefreshed} (a card was created) covers a card that did not exist at the time.
 *
 * <p>{@link #rebuild(UUID)} and {@link #rebuildAll()} are the same derivation as an explicit, idempotent maintenance
 * operation: running them on a consistent library changes nothing; after a repair or a restore they make every card
 * agree with its sources.
 */
@Component
public class CardFacetProjector {

    private static final int REBUILD_BATCH = 500;

    private final JdbcClient jdbc;
    private final BookCardFacets cards;
    private final OrganizationLock lock;

    public CardFacetProjector(JdbcClient jdbc, BookCardFacets cards) {
        this.jdbc = jdbc;
        this.cards = cards;
        this.lock = new OrganizationLock(jdbc);
    }

    @EventListener
    void on(BookCardRefreshed event) {
        refresh(event.bookId().value());
    }

    void refresh(Collection<UUID> bookIds) {
        bookIds.stream().sorted().forEach(this::refresh);
    }

    void refresh(UUID bookId) {
        lock.lock(bookId);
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
                SELECT bc.category_id FROM book_category bc WHERE bc.book_id = :id AND NOT bc.rejected_by_user
                UNION
                SELECT c.parent_id FROM book_category bc JOIN category c ON c.id = bc.category_id
                WHERE bc.book_id = :id AND NOT bc.rejected_by_user AND c.parent_id IS NOT NULL""")
                .param("id", bookId).query(UUID.class).list());
        cards.write(new BookId(bookId), new Facets(favorite, status, tags, categories));
    }

    /**
     * Rewrites the facets of one book's card from the sources. Idempotent. A book without a card is skipped.
     *
     * @return true when the book has a card
     */
    @Transactional
    public boolean rebuild(UUID bookId) {
        boolean hasCard = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_card WHERE book_id = :id)").param("id", bookId)
                .query(Boolean.class).single();
        if (hasCard) {
            refresh(bookId);
        }
        return hasCard;
    }

    /**
     * Rewrites the facets of every card from the sources. Idempotent.
     *
     * @return how many cards were rebuilt
     */
    @Transactional
    public int rebuildAll() {
        // keyset batches: memory stays flat however many books the library has
        int rebuilt = 0;
        UUID last = new UUID(0, 0);
        while (true) {
            List<UUID> ids = jdbc.sql("SELECT book_id FROM book_card WHERE book_id > :last ORDER BY book_id LIMIT :n")
                    .param("last", last).param("n", REBUILD_BATCH).query(UUID.class).list();
            if (ids.isEmpty()) {
                return rebuilt;
            }
            ids.forEach(this::rebuild);
            rebuilt += ids.size();
            last = ids.get(ids.size() - 1);
        }
    }
}
