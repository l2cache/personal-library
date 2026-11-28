package com.personallibrary.model;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** The configured vendors, substitutions and model catalog as seen right now. */
public record ModelsOverview(String profile, boolean strictVendors, List<VendorInfo> vendors,
        List<RoleSwitchInfo> roleSwitches, List<SubstitutionInfo> substitutions, List<CatalogModelInfo> models) {

    public record RoleAvailability(String role, boolean available) {
    }

    public record VendorInfo(String key, boolean credentialsPresent, List<RoleAvailability> roles) {
    }

    public record RoleSwitchInfo(String role, String vendor, String model) {
    }

    /** @param active true while the substitution takes effect: the requested vendor has no credentials */
    public record SubstitutionInfo(String vendor, String substituteVendor, String substituteModel, boolean active) {
    }

    public record CatalogModelInfo(String vendor, String model, List<String> roles, boolean supportsEffort,
            List<String> effortLevels, boolean supportsTemperature, @Schema(nullable = true) Integer contextWindow,
            boolean structuredOutput, boolean tools, @Schema(nullable = true) Integer dimensions) {
    }
}
