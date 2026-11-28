package com.personallibrary.catalog;

/**
 * Where the owner stands with a book. The organization module owns the state; the enum lives here because the card
 * facets and {@link CatalogCriteria} (which organization depends on) refer to it.
 */
public enum ReadingStatus {
    UNREAD, WANT_TO_READ, READING, FINISHED, ABANDONED
}
