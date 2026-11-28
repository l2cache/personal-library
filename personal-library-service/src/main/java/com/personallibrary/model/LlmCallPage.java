package com.personallibrary.model;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One page of the call log, newest first.
 *
 * @param nextCursor opaque position of the following page, null on the last page
 */
public record LlmCallPage(List<LlmCallSummary> items, @Schema(nullable = true) String nextCursor) {
}
