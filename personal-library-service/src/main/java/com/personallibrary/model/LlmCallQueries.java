package com.personallibrary.model;

import java.util.Optional;
import java.util.UUID;

/** Read access to the call log, for the pages that show it. Writing happens only inside the gateways. */
public interface LlmCallQueries {

    /**
     * Calls matching {@code filter}, newest first.
     *
     * @param cursor {@code nextCursor} of the previous page, null for the first page
     * @throws ModelException {@code CURSOR_INVALID} for a cursor this service did not issue
     */
    LlmCallPage list(LlmCallFilter filter, String cursor, int limit);

    Optional<LlmCallDetail> find(UUID id);
}
