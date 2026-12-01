package com.personallibrary.model;

import java.util.Optional;

/**
 * The owner's runtime switch of a role's vendor and model (Settings, "Models"), implemented where the owner's settings
 * are stored. It overrides the configured switch ({@code personal-library.models.roles.<role>}) and the vendor each
 * prompt or decision file requests; clearing it returns to the configuration.
 */
public interface RoleSwitches {

    /** No runtime switches: only the configuration decides. */
    RoleSwitches NONE = role -> Optional.empty();

    /** The owner's switch of the role, empty when none is set. */
    Optional<ModelProperties.Choice> runtime(ModelRole role);
}
