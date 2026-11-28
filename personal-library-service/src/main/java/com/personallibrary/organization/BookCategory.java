package com.personallibrary.organization;

import java.util.UUID;

/**
 * A category on a book, one row per book and category. {@code source} says who assigned it; {@code confidence} and
 * {@code llmCallId} are set for model assignments. A model assignment the owner removed stays with
 * {@code rejectedByUser}, so the model does not assign it again.
 */
public record BookCategory(UUID categoryId, TagSource source, Double confidence, boolean rejectedByUser,
        UUID llmCallId) {

    public static BookCategory byUser(UUID categoryId) {
        return new BookCategory(categoryId, TagSource.USER, null, false, null);
    }
}
