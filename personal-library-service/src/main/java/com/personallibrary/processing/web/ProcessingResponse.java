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
 * because a vendor call failed; retrying the book runs it again.
 */
public record ProcessingResponse(IndexingStatus indexingStatus, IndexingMode indexingMode,
        List<StageResponse> stages) {

    public record StageResponse(String stage, List<String> after, String status, int attempts,
            @Schema(nullable = true) Instant startedAt, @Schema(nullable = true) Instant finishedAt,
            @Schema(nullable = true) String summary, @Schema(nullable = true) String error,
            @Schema(nullable = true) String degradedReason) {
    }

    static ProcessingResponse of(ProcessingView view) {
        return new ProcessingResponse(view.indexingStatus(), view.mode(), view.stages().stream()
                .map(s -> new StageResponse(s.stage().value(), s.after().stream().map(k -> k.value()).sorted().toList(),
                        s.status(), s.attempts(), s.startedAt(), s.finishedAt(), s.summary(), s.error(), s.degradedReason()))
                .toList());
    }
}
