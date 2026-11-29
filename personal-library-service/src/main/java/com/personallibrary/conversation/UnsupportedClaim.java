package com.personallibrary.conversation;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A sentence of a strict-mode answer that the claim check did not accept and the repair pass did not remove or fix:
 * stored with the message and shown as unsupported.
 *
 * @param reason      {@code UNCITED} (a substantive sentence without a citation) or {@code UNSUPPORTED} (cited, but the
 *                    cited passages do not support it)
 * @param probability the probability that the cited passages support it; null for an uncited sentence
 */
public record UnsupportedClaim(String sentence, List<String> labels, String reason,
        @Schema(nullable = true) Double probability) {

    public UnsupportedClaim {
        labels = List.copyOf(labels);
    }
}
