package com.personallibrary.model;

import java.util.Map;

/** A generation request: the prompt file to render, its variables and per-request choices. */
public record PromptCall(String promptId, Map<String, Object> variables, ModelOverride overrides,
        CallContext context) {

    public PromptCall {
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        overrides = overrides == null ? ModelOverride.NONE : overrides;
    }

    public static PromptCall of(String promptId, Map<String, Object> variables, CallContext context) {
        return new PromptCall(promptId, variables, ModelOverride.NONE, context);
    }

    public PromptCall withOverrides(ModelOverride overrides) {
        return new PromptCall(promptId, variables, overrides, context);
    }
}
