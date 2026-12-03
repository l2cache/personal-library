package com.personallibrary.organization;

import java.util.Collection;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Serialises changes to what the owner organises about one book (tags, categories, reading state, the card facets
 * derived from them). The lock is a transaction-scoped advisory lock on the book, taken before the state is read, so
 * two concurrent changes of one book run one after the other instead of failing on a primary key; it is released with
 * the transaction. Reentrant within a session. Locks of several books are taken in id order, so they cannot deadlock.
 */
@Component
class OrganizationLock {

    private final JdbcClient jdbc;

    OrganizationLock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void lock(UUID bookId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", "organization:" + bookId)
                .query().singleRow();
    }

    /** Serialises changes to the books and the order of one manual collection. */
    void lockCollection(UUID collectionId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "organization:collection:" + collectionId).query().singleRow();
    }

    /**
     * Serialises changes to the taxonomy (creating, renaming and moving categories) with what reads it to create a
     * category by name, so two requests that both find one missing do not both create it. Taken before the taxonomy is
     * read and before any book lock (moving a category refreshes the facets of its books, which takes theirs).
     */
    void lockTaxonomy() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('organization:taxonomy', 0))").query().singleRow();
    }

    /**
     * Serialises "never suggest" with the classification run that checks the ban before it inserts a suggestion.
     * Taken after a book's lock; nothing else is requested while it is held.
     */
    void lockBans() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('organization:suggestion-bans', 0))").query()
                .singleRow();
    }

    void lockAll(Collection<UUID> bookIds) {
        bookIds.stream().sorted().forEach(this::lock);
    }
}
