package com.personallibrary.catalog;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * What the grid card says about a book whose indexing waits for a vendor batch: when the batch was submitted and how
 * many of its requests the vendor has answered. Written by the processing pipeline through {@link IndexingProgress};
 * absent when no batch is outstanding.
 *
 * @param submittedAt null while the vendor has not confirmed the submit
 */
public record BatchHint(Instant submittedAt, int done, int requests) {

    static BatchHint of(OffsetDateTime submittedAt, Integer done, Integer requests) {
        return requests == null ? null
                : new BatchHint(submittedAt == null ? null : submittedAt.toInstant(), done == null ? 0 : done, requests);
    }
}
