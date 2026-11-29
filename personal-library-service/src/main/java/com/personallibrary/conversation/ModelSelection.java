package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnore;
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

    /** Nothing chosen: the prompt file's model and no effort or temperature. */
    @JsonIgnore
    public boolean isEmpty() {
        return vendor == null && model == null && effort == null && temperature == null;
    }

    /**
     * This selection changed by a partial one. Naming a vendor or a model replaces both (they belong together); effort and
     * temperature replace each on its own, so an override of one value does not ask the sender for the others. An empty
     * override ({@code {}}) is an explicit "nothing chosen" and resets everything to the prompt's own model.
     */
    public ModelSelection merge(ModelSelection override) {
        if (override == null) {
            return this;
        }
        if (override.isEmpty()) {
            return DEFAULT;
        }
        boolean names = override.vendor != null || override.model != null;
        return new ModelSelection(names ? override.vendor : vendor, names ? override.model : model,
                override.effort != null ? override.effort : effort,
                override.temperature != null ? override.temperature : temperature);
    }
}
