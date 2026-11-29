package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.retrieval.RetrievalPatch;
import com.personallibrary.retrieval.ScopeDocument;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What an answer is made again with that the first time was different: only what is given changes, everything else stays as
 * the answer being made again had it ({@link ConversationSettings#regeneratedWith}).
 *
 * <p>The source scope is not among the things that can change. Another scope asks another question (it answers from other
 * books), which is a new conversation or a new question on a branch, not another version of the same answer. A
 * {@code scope} in the request is refused ({@code SCOPE_NOT_REGENERABLE}); the component exists so that the refusal can say
 * so instead of the scope being ignored without a word.
 *
 * @param grounding       another grounding mode
 * @param model           another model; a part left out (vendor, model, effort, temperature) stays; {@code {}} resets to the prompt's own
 * @param retrieval       the retrieval settings that change, field by field
 * @param relevanceFilter turn the relevance filter on or off
 * @param scope           never allowed
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RegenerateOverride(@Schema(nullable = true) GroundingMode grounding,
        @Schema(nullable = true) ModelSelection model, @Schema(nullable = true) RetrievalPatch retrieval,
        @Schema(nullable = true) Boolean relevanceFilter,
        @Schema(nullable = true, description = "Not allowed: another scope is another question") ScopeDocument scope) {

    public static RegenerateOverride none() {
        return new RegenerateOverride(null, null, null, null, null);
    }
}
