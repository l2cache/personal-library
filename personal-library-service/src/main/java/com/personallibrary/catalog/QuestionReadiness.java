package com.personallibrary.catalog;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * That a book can be used for questions: every chunk of it is embedded in the embedding space named {@code space}.
 * Written by the processing pipeline through {@link IndexingProgress}; absent (null in the book's views) while the
 * book is not ready, and again when it must be indexed anew (changed text, another embedding space).
 *
 * @param empty true when the book has a text layer but no passage to index (every section is a contents or an index,
 *              or the text is blank): there is nothing to embed and nothing to ask the book, which is a state of its
 *              own and not a failure
 */
public record QuestionReadiness(String space, Instant readyAt, boolean empty) {

    static QuestionReadiness of(String space, OffsetDateTime readyAt, boolean empty) {
        return space == null || readyAt == null ? null : new QuestionReadiness(space, readyAt.toInstant(), empty);
    }
}
