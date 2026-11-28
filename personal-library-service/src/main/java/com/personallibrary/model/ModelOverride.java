package com.personallibrary.model;

/**
 * Per-request choices that win over everything else (vendor/model selection of a conversation, test calls). Any
 * component may be null. A vendor without a model selects that vendor's first catalog model for the role.
 */
public record ModelOverride(String vendor, String model, Effort effort, Double temperature, Integer maxTokens) {

    public static final ModelOverride NONE = new ModelOverride(null, null, null, null, null);

    public static ModelOverride model(String vendor, String model) {
        return new ModelOverride(vendor, model, null, null, null);
    }
}
