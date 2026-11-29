package com.personallibrary.model;

import java.util.List;
import java.util.Map;

/**
 * A generation request: the prompt file to render, its variables and per-request choices.
 *
 * @param schemaEnums values for the properties of the output schema that name {@code "x-enum-from": "<name>"}: the property
 *                    becomes an {@code enum} of them, so that the model can only name what this request allows (the keys of
 *                    the authors of a comparison); a marked property without values here stays a plain string
 * @param attachments images sent with the user message; a model without image input (catalog {@code vision}) is called
 *                    without them and the call row says so under {@code parameters.ignored}
 */
public record PromptCall(String promptId, Map<String, Object> variables, ModelOverride overrides,
        CallContext context, List<MediaAttachment> attachments, Map<String, List<String>> schemaEnums) {

    public PromptCall {
        schemaEnums = schemaEnums == null ? Map.of() : Map.copyOf(schemaEnums);
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        overrides = overrides == null ? ModelOverride.NONE : overrides;
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public PromptCall(String promptId, Map<String, Object> variables, ModelOverride overrides, CallContext context,
            List<MediaAttachment> attachments) {
        this(promptId, variables, overrides, context, attachments, Map.of());
    }

    public PromptCall(String promptId, Map<String, Object> variables, ModelOverride overrides, CallContext context) {
        this(promptId, variables, overrides, context, List.of(), Map.of());
    }

    public PromptCall withSchemaEnums(Map<String, List<String>> schemaEnums) {
        return new PromptCall(promptId, variables, overrides, context, attachments, schemaEnums);
    }

    public PromptCall withAttachments(List<MediaAttachment> attachments) {
        return new PromptCall(promptId, variables, overrides, context, attachments, schemaEnums);
    }

    public static PromptCall of(String promptId, Map<String, Object> variables, CallContext context) {
        return new PromptCall(promptId, variables, ModelOverride.NONE, context);
    }

    public PromptCall withOverrides(ModelOverride overrides) {
        return new PromptCall(promptId, variables, overrides, context, attachments, schemaEnums);
    }
}
