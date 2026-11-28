package com.personallibrary.catalog;

import java.util.UUID;

/** An author of a book; the position in the list is the order on the title page. */
public record BookAuthor(UUID authorId, String role) {

    public static final String AUTHOR = "AUTHOR";

    public BookAuthor(UUID authorId) {
        this(authorId, AUTHOR);
    }
}
