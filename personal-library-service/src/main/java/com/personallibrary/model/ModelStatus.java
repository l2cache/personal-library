package com.personallibrary.model;

/** Read access to the model configuration, for the settings page. */
public interface ModelStatus {

    ModelsOverview overview();

    /**
     * Checks a role switch the owner asks for and completes it: the role is generation or classification, the vendor is
     * known and serves the role, the model is in the catalog for the role ({@code model} null: the vendor's first
     * catalog model of the role). A vendor without an API key is accepted (the effect shows its substitution).
     *
     * @return the vendor and the model to store
     * @throws ModelException 400 {@code ROLE_SWITCH_INVALID}
     */
    ModelProperties.Choice checkRoleSwitch(ModelRole role, String vendor, String model);
}
