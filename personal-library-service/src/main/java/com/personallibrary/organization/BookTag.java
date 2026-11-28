package com.personallibrary.organization;

import java.util.UUID;

/**
 * A tag on a book. {@code confidence} and {@code llmCallId} are set for model tags; a user may reject a model tag
 * without deleting it.
 */
public record BookTag(UUID tagId, TagSource source, Double confidence, boolean rejectedByUser, UUID llmCallId) {

    public static BookTag byUser(UUID tagId) {
        return new BookTag(tagId, TagSource.USER, null, false, null);
    }
}
