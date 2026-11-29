package com.personallibrary.retrieval;

/** The five ways to say which books a question may consult. */
public enum ScopeKind {
    /** Every book that is ready for questions. */
    LIBRARY,
    /** The books of one collection, evaluated when the question is asked. */
    COLLECTION,
    /** An explicit list of books. */
    SELECTED_BOOKS,
    /** One book. */
    BOOK,
    /** One chapter or section of one book, with everything below it. */
    SECTION
}
