package com.personallibrary.model;

import java.util.UUID;

/**
 * @param text           the model's answer
 * @param structuredJson the answer as JSON when the prompt declares an output schema, otherwise null
 * @param callId         id of the call-log row
 * @param answeringModel the model id the vendor reports (for example a dated version of the requested alias)
 * @param promptVersion  {@code version} of the prompt file that was used
 */
public record GenerationResult(UUID callId, String text, String structuredJson, TokenUsage usage,
        ResolvedModel model, String answeringModel, int promptVersion, UUID promptRevisionId, long latencyMs) {
}
