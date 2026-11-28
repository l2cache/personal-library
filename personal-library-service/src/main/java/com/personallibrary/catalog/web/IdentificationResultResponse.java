package com.personallibrary.catalog.web;

import java.util.UUID;

import com.personallibrary.catalog.IdentificationOutcome.Result;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The answer of "identify again": the book as it is now and what the run did.
 *
 * @param outcome {@code IDENTIFIED} (the model's answer was applied), {@code KEPT} (the model gave no usable answer and
 *                the earlier identification was kept) or {@code FALLBACK} (the book has no model- or owner-sourced title)
 * @param message why the answer was not applied, null for {@code IDENTIFIED}
 * @param callId  the model call of this run
 */
public record IdentificationResultResponse(BookDetail book, Result outcome, @Schema(nullable = true) String message,
        @Schema(nullable = true) UUID callId) {
}
