package com.personallibrary.conversation;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.retrieval.FoundPassage;

/**
 * What a text that is not a conversation answer (a discovery result) needs to rest on passages the way an answer does:
 * the labelled passages as a model is shown them, the claim check of strict grounding, citations of the same shape as the
 * citations of an answer (stored with the owner they belong to) and the model choice a request may carry.
 */
public interface GroundedEvidence {

    /** A passage with the label ({@code P1}) a model cites it by. */
    record Passage(String label, FoundPassage passage) {
    }

    /** A statement of a result with the passage labels it cites; {@code id} is unique in one check. */
    record Claim(String id, String text, List<String> labels) {
    }

    /**
     * What the claim check said.
     *
     * @param ran         the check was asked; false when it could not run ({@code reason} says why)
     * @param checked     claims put to it
     * @param unsupported ids of the claims the cited passages do not support (a claim without a label is one)
     * @param unchecked   ids of the claims without a usable verdict
     */
    record Verdicts(boolean ran, int checked, Set<String> unsupported, Set<String> unchecked, String reason) {
    }

    /** A citation to make: the passage {@code label} and the statement it supports (the span is narrowed to it). */
    record Cited(String label, String claim) {
    }

    /** The passages as the prompts list them: {@code label}, {@code title}, {@code header} and {@code text} per passage. */
    List<Map<String, Object>> promptPassages(List<Passage> passages);

    /** The claims put to {@code answer/claim-support}, each against the passages it cites and nothing else. */
    Verdicts check(List<Claim> claims, List<Passage> passages, CallContext context);

    /**
     * Makes the citations of a discovery run, one per {@code cited} entry in its order (ordinal 1, 2, ...), stores them
     * with the run and returns them. A label that is not among the passages is skipped.
     */
    List<Citation> cite(UUID discoveryRunId, List<Cited> cited, List<Passage> passages);

    /** The citations of a run in ordinal order. */
    List<Citation> citationsOf(UUID discoveryRunId);

    /**
     * What a generation call is made with for the selection (null: the prompt's own model).
     *
     * @throws com.personallibrary.shared.ApiException {@code MODEL_SELECTION_INVALID}, {@code MODEL_NOT_IN_CATALOG},
     *                                                  {@code TEMPERATURE_INVALID} (400)
     */
    ModelOverride override(ModelSelection selection, String promptId);
}
