package com.personallibrary.catalog;

import java.util.UUID;

/**
 * Outcome of the identification step, embedded in {@link Book} (columns {@code identification_state},
 * {@code identification_failure}, {@code identification_call_id}).
 *
 * @param failure the reason the model could not identify the book (state {@code FALLBACK}), otherwise null
 * @param callId  the {@code llm_call} row of the last identification attempt, null when no call was made or logged
 */
public record IdentificationStatus(IdentificationState state, String failure, UUID callId) {

    public static final IdentificationStatus PENDING = new IdentificationStatus(IdentificationState.PENDING, null,
            null);
}
