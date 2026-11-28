package com.personallibrary.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/** The complete call-log row. {@code parameters}, {@code request}, {@code response} and {@code result} are JSON. */
public record LlmCallDetail(UUID id, Instant startedAt, @Schema(nullable = true) Instant finishedAt, String purpose,
        String role, String mode, @Schema(nullable = true) String promptId,
        @Schema(nullable = true) Integer promptVersion, @Schema(nullable = true) UUID promptRevisionId,
        String vendorRequested, String modelRequested, String vendor, String model, boolean substituted,
        String status, @Schema(nullable = true) String error, @Schema(nullable = true) Integer inputTokens,
        @Schema(nullable = true) Integer outputTokens, @Schema(nullable = true) Integer cacheReadTokens,
        @Schema(nullable = true) Integer cacheWriteTokens, @Schema(nullable = true) Integer reasoningTokens,
        @Schema(nullable = true) Long latencyMs, UUID traceId, @Schema(nullable = true) UUID parentCallId,
        @Schema(nullable = true) UUID bookId, @Schema(nullable = true) UUID conversationId,
        @Schema(nullable = true) UUID messageId, @Schema(nullable = true) UUID modelBatchId,
        @Schema(nullable = true) String batchCustomId, Map<String, Object> parameters, Map<String, Object> request,
        @Schema(nullable = true) Map<String, Object> response, @Schema(nullable = true) Map<String, Object> result,
        @Schema(nullable = true) String responseText) {
}
