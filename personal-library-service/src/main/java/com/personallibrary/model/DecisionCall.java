package com.personallibrary.model;

import java.util.Map;

/**
 * A classification request: the decision file to render, its variables and per-request choices.
 *
 * @param decisionId id of a prompt file with role {@code classification}, for example {@code system/ping-decision}
 */
public record DecisionCall(String decisionId, Map<String, Object> variables, ModelOverride overrides,
        CallContext context, DecisionPriority priority) {

    public DecisionCall {
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        overrides = overrides == null ? ModelOverride.NONE : overrides;
        priority = priority == null ? DecisionPriority.BACKGROUND : priority;
    }

    public static DecisionCall of(String decisionId, Map<String, Object> variables, CallContext context) {
        return new DecisionCall(decisionId, variables, ModelOverride.NONE, context, DecisionPriority.BACKGROUND);
    }

    public DecisionCall withOverrides(ModelOverride overrides) {
        return new DecisionCall(decisionId, variables, overrides, context, priority);
    }

    public DecisionCall withPriority(DecisionPriority priority) {
        return new DecisionCall(decisionId, variables, overrides, context, priority);
    }
}
