package com.personallibrary.model;

import java.util.List;
import java.util.Map;

/**
 * Produces the answer of the offline stub vendor for one prompt id. Implement it as a bean next to the code that owns
 * the prompt; beans are discovered by component scan, there is no registry to edit.
 */
public interface StubResponder {

    /** Id of the generation prompt this responder answers. */
    String promptId();

    /** @return the answer text; JSON when the prompt declares an output schema */
    String respond(Request request);

    /**
     * Why the stub vendor says it stopped after {@code answer}: {@code stop} by default, {@code length} to simulate an
     * answer cut off at the output limit.
     */
    default String finishReason(Request request, String answer) {
        return "stop";
    }

    /**
     * @param variables the variables the prompt was rendered with
     * @param system    the rendered system section, may be empty
     * @param user      the rendered user section
     * @param tools     tools offered to the model; a responder may invoke their handlers itself
     * @param attachments images that were sent with the request, empty for none
     */
    record Request(String promptId, Map<String, Object> variables, String system, String user,
            String outputSchemaJson, List<GenerationTool> tools, List<MediaAttachment> attachments) {

        public Request(String promptId, Map<String, Object> variables, String system, String user,
                String outputSchemaJson, List<GenerationTool> tools) {
            this(promptId, variables, system, user, outputSchemaJson, tools, List.of());
        }
    }
}
