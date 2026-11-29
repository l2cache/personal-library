package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.model.Effort;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The generation model a conversation or a message asks for. {@code vendor} and {@code model} are both set or both null
 * (null: the model the prompt file requests); {@code effort} and {@code temperature} are optional. Checked against the
 * model catalog when it is stored ({@code ModelSelections}); a value the model does not support is recorded as
 * ignored, never sent.
 *
 * @param temperature 0 to 2; only models that support it receive it
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ModelSelection(@Schema(nullable = true) String vendor, @Schema(nullable = true) String model,
        @Schema(nullable = true) Effort effort, @Schema(nullable = true) Double temperature) {

    public static final ModelSelection DEFAULT = new ModelSelection(null, null, null, null);
}
