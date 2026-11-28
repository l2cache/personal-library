package com.personallibrary.model;

import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One line of the call log: everything except the request and response bodies.
 *
 * @param substituted the effective vendor differs from the requested one
 * @param status      {@code SUCCEEDED}, {@code ERROR}, or {@code CANCELLED} (the consumer of a stream went away)
 */
public record LlmCallSummary(UUID id, Instant startedAt, String purpose, String role, String mode,
        @Schema(nullable = true) String promptId, @Schema(nullable = true) Integer promptVersion,
        String vendorRequested, String modelRequested, String vendor, String model, boolean substituted,
        String status, @Schema(nullable = true) Integer inputTokens, @Schema(nullable = true) Integer outputTokens,
        @Schema(nullable = true) Long latencyMs, UUID traceId, @Schema(nullable = true) UUID bookId,
        @Schema(nullable = true) String error) {
}
