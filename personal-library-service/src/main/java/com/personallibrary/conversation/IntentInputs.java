package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What an intent needs besides the question. Stored with the exchange, so that a conversation that is opened again shows
 * what it was asked with, and another version of the answer starts from it.
 *
 * @param problem  {@code APPLY}: the situation or problem the ideas are applied to
 * @param language {@code TRANSLATE_EXPLAIN}: the language the explanation is written in; null: the owner's setting, else
 *                 the language of the question. The language that was used is recorded in the stored inputs
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IntentInputs(@Schema(nullable = true) String problem, @Schema(nullable = true) String language) {

    /** Longest problem accepted (characters). */
    public static final int MAX_PROBLEM_CHARS = 4000;

    public static final IntentInputs NONE = new IntentInputs(null, null);

    public IntentInputs with(String problem, String language) {
        return new IntentInputs(problem, language);
    }
}
