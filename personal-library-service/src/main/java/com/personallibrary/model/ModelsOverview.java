package com.personallibrary.model;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** The configured vendors, substitutions and model catalog as seen right now. */
public record ModelsOverview(String profile, boolean strictVendors, List<VendorInfo> vendors,
        List<RoleSwitchInfo> roleSwitches, List<SubstitutionInfo> substitutions, List<CatalogModelInfo> models,
        ClassificationInfo classification, List<RoleEffect> roleEffects) {

    /**
     * What the owner's choice of vendor for one role comes to right now, shown for the shipped reference file of the
     * role ({@code system/ping} for generation, {@code system/ping-decision} for classification), which stands for
     * how any file of the role resolves: the vendor and model the file itself asks for ({@code file*}), the role
     * switch in force and where it comes from ({@code runtime}: set in Settings; {@code configuration}), what is
     * requested after the switch ({@code requested*}), and who answers ({@code vendor}/{@code model}) with the
     * substitution state.
     *
     * @param problem why no vendor can answer (no key and no substitute, strict mode), null when one can
     */
    public record RoleEffect(String role, @Schema(nullable = true) String fileVendor,
            @Schema(nullable = true) String fileModel, @Schema(nullable = true) String switchVendor,
            @Schema(nullable = true) String switchModel, @Schema(nullable = true) String switchSource,
            @Schema(nullable = true) String requestedVendor, @Schema(nullable = true) String requestedModel,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) String model, boolean substituted,
            @Schema(nullable = true) String substitutionReason, @Schema(nullable = true) String problem) {
    }

    /**
     * How a classification decision is resolved right now, shown for the shipped ping decision: the vendor and the
     * pinned model its file requests, who would answer, and whether that is a substitution.
     *
     * @param problem why no vendor can answer (nothing available, strict mode), null when one can
     */
    public record ClassificationInfo(@Schema(nullable = true) String vendorRequested,
            @Schema(nullable = true) String modelRequested, @Schema(nullable = true) String vendor,
            @Schema(nullable = true) String model, boolean substituted, @Schema(nullable = true) String source,
            @Schema(nullable = true) String problem) {
    }

    public record RoleAvailability(String role, boolean available) {
    }

    public record VendorInfo(String key, boolean credentialsPresent, List<RoleAvailability> roles) {
    }

    public record RoleSwitchInfo(String role, String vendor, String model, String source) {
    }

    /** @param active true while the substitution takes effect: the requested vendor has no credentials */
    public record SubstitutionInfo(String vendor, String substituteVendor, String substituteModel, boolean active) {
    }

    public record CatalogModelInfo(String vendor, String model, List<String> roles, boolean supportsEffort,
            List<String> effortLevels, boolean supportsTemperature, @Schema(nullable = true) Integer contextWindow,
            boolean structuredOutput, boolean tools, @Schema(nullable = true) Integer dimensions) {
    }
}
