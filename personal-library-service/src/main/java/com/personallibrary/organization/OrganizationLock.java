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
     * Serialises the creation of categories by name, so two requests that both find a category missing do not both
     * create it. Taken before the taxonomy is read; never held while waiting for a book lock.
     */
    void lockTaxonomy() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('organization:taxonomy', 0))").query().singleRow();
    }

    void lockAll(Collection<UUID> bookIds) {
        bookIds.stream().sorted().forEach(this::lock);
    }
}
