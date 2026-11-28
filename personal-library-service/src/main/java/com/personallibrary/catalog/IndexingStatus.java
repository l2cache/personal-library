package com.personallibrary.catalog;

/**
 * Where a book stands in indexing, aggregated from its processing jobs: {@code PENDING} before any stage started,
 * {@code RUNNING} while stages run, {@code AWAITING_BATCH} while a vendor batch is outstanding,
 * {@code BATCH_INCOMPLETE} when batch indexing could not finish and the owner has to decide, {@code READY} when every
 * registered stage finished, {@code FAILED} when a stage ran out of retries and {@code NO_TEXT_LAYER} when the PDF has
 * no usable text (a scan), which no later stage can work around.
 */
public enum IndexingStatus {
    PENDING, RUNNING, AWAITING_BATCH, BATCH_INCOMPLETE, READY, FAILED, NO_TEXT_LAYER
}
