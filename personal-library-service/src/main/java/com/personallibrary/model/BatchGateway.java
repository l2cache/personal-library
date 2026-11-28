package com.personallibrary.model;

import java.util.List;
import java.util.UUID;

/** Deferred generation: submit many prompts, poll, read results by custom id. Generation prompts only. */
public interface BatchGateway {

    record BatchItem(String customId, PromptCall call) {
    }

    record BatchHandle(UUID batchId, String vendor) {
    }

    enum BatchState { IN_PROGRESS, COMPLETED }

    record BatchItemResult(String customId, boolean succeeded, GenerationResult result, String error) {
    }

    BatchHandle submit(List<BatchItem> items);

    BatchState poll(BatchHandle handle);

    /** Results of a completed batch, matched to items by custom id (never by position). */
    List<BatchItemResult> results(BatchHandle handle);
}
