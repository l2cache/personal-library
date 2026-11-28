package com.personallibrary.model;

import java.util.UUID;

/**
 * Published after the state or the progress of a batch of a book changed (the vendor answered more requests, the
 * batch ended, was given up or could not be collected). Listeners refresh what they show about the book.
 */
public record BatchProgressed(UUID bookId) {
}
