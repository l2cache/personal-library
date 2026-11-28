package com.personallibrary.model;

/**
 * Typed classification: renders a decision file, asks the resolved decision vendor its questions and returns typed
 * answers with the file's thresholds applied. Every vendor request leaves one {@code llm_call} row, mode
 * {@code DECISION}. Decisions always run online; there is no batch path.
 */
public interface ClassificationGateway {

    /**
     * @throws ModelException {@code PROMPT_NOT_FOUND}, {@code PROMPT_WRONG_ROLE}, {@code PROMPT_VARIABLES_MISMATCH},
     *                        {@code DECISION_TOO_MANY_OPTIONS}, {@code DECISION_TOO_LARGE},
     *                        {@code DECISION_REQUEST_INVALID}, {@code VENDOR_AUTH_FAILED}, {@code MODEL_*}
     */
    DecisionOutcome decide(DecisionCall call);
}
