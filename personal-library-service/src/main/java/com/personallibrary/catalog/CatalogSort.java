package com.personallibrary.catalog;

/** The order of a catalog search; every order ends in the book id, so keyset pages are stable. */
public enum CatalogSort {
    /** Best match of the criteria's text first; only valid when the criteria have text. */
    RELEVANCE,
    /** Newest upload first. */
    ADDED,
    /** Alphabetical by title, accents and case ignored. */
    TITLE
}
