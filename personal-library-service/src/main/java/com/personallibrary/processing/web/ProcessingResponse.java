package com.personallibrary.processing.web;

import java.time.Instant;
import java.util.List;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.processing.ProcessingView;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The processing state of a book: the aggregated status and the stages in pipeline order. {@code status} of a stage
 * is PENDING, RUNNING, AWAITING_BATCH, DONE, FAILED or SKIPPED; {@code summary} says what a finished stage found and
 * {@code error} why the last attempt failed. A DONE stage with a {@code degradedReason} ended with a fallback result
 * because a vendor call failed; retrying the book runs it again. {@code waitingForOwner}: the stage is queued but cannot
 * go on until the owner decides about the batch indexing of another stage (a client need not poll for it).
 */
public record ProcessingResponse(IndexingStatus indexingStatus, IndexingMode indexingMode,
        List<StageResponse> stages) {

    public record StageResponse(String stage, List<String> after, String status, int attempts,
            @Schema(nullable = true) Instant startedAt, @Schema(nullable = true) Instant finishedAt,
            @Schema(nullable = true) String summary, @Schema(nullable = true) String error,
            @Schema(nullable = true) String degradedReason, @Schema(nullable = true) BatchResponse batch,
            boolean enrichment, boolean waitingForOwner) {
    }

    /**
     * The vendor batch work a stage waits for: {@code requests} sent, {@code done} answered by the vendor so far,
     * {@code failed} ended without an answer (asked again later); {@code detail} says what is wrong, if anything.
     */
    public record BatchResponse(String vendor, @Schema(nullable = true) Instant submittedAt,
            @Schema(nullable = true) Instant expiresAt, int batches, int requests, int done, int failed,
            @Schema(nullable = true) String detail) {
    }

    static ProcessingResponse of(ProcessingView view) {
        return new ProcessingResponse(view.indexingStatus(), view.mode(), view.stages().stream()
                .map(s -> new StageResponse(s.stage().value(), s.after().stream().map(k -> k.value()).sorted().toList(),
                        s.status(), s.attempts(), s.startedAt(), s.finishedAt(), s.summary(), s.error(), s.degradedReason(),
                        s.batch() == null ? null : new BatchResponse(s.batch().vendor(), s.batch().submittedAt(),
                                s.batch().expiresAt(), s.batch().batches(), s.batch().requests(), s.batch().done(),
                                s.batch().failed(), s.batch().detail()),
                        s.enrichment(), s.waitingForOwner()))
                .toList());
    }
}
