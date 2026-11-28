package com.personallibrary.model;

import java.util.UUID;

/**
 * @param text           the model's answer
 * @param structuredJson the answer as JSON when the prompt declares an output schema, otherwise null
 * @param callId         id of the call-log row
 * @param answeringModel the model id the vendor reports (for example a dated version of the requested alias)
 * @param promptVersion  {@code version} of the prompt file that was used
 * @param finishReason   why the vendor stopped, as it reports it (for example {@code stop}, {@code end_turn},
 *                       {@code length}, {@code max_tokens}); null when it reports none
 */
public record GenerationResult(UUID callId, String text, String structuredJson, TokenUsage usage,
        ResolvedModel model, String answeringModel, int promptVersion, UUID promptRevisionId, long latencyMs,
        String finishReason) {

    /** True when the vendor stopped because the answer reached the output limit. */
    public boolean truncated() {
        return isLengthStop(finishReason);
    }

    /** True for the finish reasons that mean the output limit was reached (any vendor's spelling). */
    public static boolean isLengthStop(String finishReason) {
        if (finishReason == null) {
            return false;
        }
        String reason = finishReason.toLowerCase(java.util.Locale.ROOT);
        return reason.equals("length") || reason.equals("max_tokens") || reason.equals("max_output_tokens")
                || reason.equals("model_context_window_exceeded");
    }
}
