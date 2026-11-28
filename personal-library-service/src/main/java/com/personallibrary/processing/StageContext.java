package com.personallibrary.processing;

import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.shared.BookId;

/**
 * What a stage knows about the run it executes in.
 *
 * @param attempt 1 for the first execution, higher for a retry
 * @param traceId the trace of this execution; model calls made by the stage are logged under it
 */
public record StageContext(BookId bookId, IndexingMode mode, int attempt, UUID traceId) {
}
