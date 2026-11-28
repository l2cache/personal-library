package com.personallibrary.model;

import java.util.List;
import java.util.function.Consumer;

/**
 * Text generation through the configured vendors. Every call renders a prompt file, resolves the effective
 * vendor/model, and writes to the call log.
 */
public interface GenerationGateway {

    /** One request; the result carries structured JSON when the prompt declares an output schema. */
    GenerationResult complete(PromptCall call);

    /** Like {@link #complete} but delivers text deltas to {@code sink} while the answer is produced. */
    GenerationResult stream(PromptCall call, Consumer<String> sink);

    /**
     * Lets the model call {@code tools}; after {@code maxRounds} rounds of tool calls the model gets no further tool
     * results and has to answer. The whole exchange is one call-log row; each tool invocation is listed in its
     * {@code response.mapped.toolInvocations}.
     */
    GenerationResult withTools(PromptCall call, List<GenerationTool> tools, int maxRounds);
}
