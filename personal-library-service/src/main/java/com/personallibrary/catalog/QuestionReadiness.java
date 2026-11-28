package com.personallibrary.catalog;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * That a book can be used for questions: every chunk of it is embedded in the embedding space named {@code space}.
 * Written by the processing pipeline through {@link IndexingProgress}; absent (null in the book's views) while the
 * book is not ready, and again when it must be indexed anew (changed text, another embedding space).
 */
public record QuestionReadiness(String space, Instant readyAt) {

    static QuestionReadiness of(String space, OffsetDateTime readyAt) {
        return space == null || readyAt == null ? null : new QuestionReadiness(space, readyAt.toInstant());
    }
}
