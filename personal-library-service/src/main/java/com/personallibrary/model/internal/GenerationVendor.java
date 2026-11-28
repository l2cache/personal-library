package com.personallibrary.model.internal;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.personallibrary.model.Effort;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.MediaAttachment;
import com.personallibrary.model.TokenUsage;

/** Adapter of one vendor for the generation role. Parameters in the request are already capability-checked. */
public interface GenerationVendor {

    /**
     * @param effort           null when none is sent
     * @param outputSchemaJson JSON schema for structured output, null for free text
     * @param tools            tools offered to the model, empty for none
     * @param maxToolRounds    rounds of tool results the model may receive
     * @param variables        template variables (used by the stub vendor to build its answer)
     * @param attachments      images for the user message, empty for none
     */
    record Request(String promptId, Map<String, Object> variables, String model, String system, String user,
            Integer maxTokens, Effort effort, Double temperature, String outputSchemaJson,
            List<GenerationTool> tools, int maxToolRounds, List<MediaAttachment> attachments) {

        public Request(String promptId, Map<String, Object> variables, String model, String system, String user,
                Integer maxTokens, Effort effort, Double temperature, String outputSchemaJson,
                List<GenerationTool> tools, int maxToolRounds) {
            this(promptId, variables, model, system, user, maxTokens, effort, temperature, outputSchemaJson, tools,
                    maxToolRounds, List.of());
        }
    }

    /**
     * @param answeringModel model id reported by the vendor
     * @param raw            the vendor response as far as the client exposes it, stored in the call log
     */
    record Response(String text, TokenUsage usage, String answeringModel, String finishReason,
            Map<String, Object> raw) {
    }

    String key();

    Response call(Request request);

    Response stream(Request request, Consumer<String> sink);
}
