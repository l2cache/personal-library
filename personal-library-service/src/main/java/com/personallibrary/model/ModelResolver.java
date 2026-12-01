package com.personallibrary.model;

import java.util.Optional;

import org.springframework.http.HttpStatus;

/**
 * Decides which vendor and model answer a call. Order: per-request override, role switch (the owner's runtime switch,
 * else {@code personal-library.models.roles.<role>}), the prompt file's own request. Only then, if the requested vendor
 * has no credentials, the configured substitution applies (or the call fails in strict mode). A vendor whose key is
 * present but rejected is never substituted: the call fails when it is made.
 */
public class ModelResolver {

    /** What the resolver needs to know about vendors. */
    public interface VendorAvailability {
        boolean known(String vendor);

        boolean serves(String vendor, ModelRole role);

        boolean hasCredentials(String vendor);
    }

    private final ModelProperties properties;
    private final VendorAvailability vendors;
    private final ModelCatalog catalog;
    private final boolean stubProfile;
    private final RoleSwitches runtimeSwitches;

    public ModelResolver(ModelProperties properties, VendorAvailability vendors, ModelCatalog catalog,
            boolean stubProfile) {
        this(properties, vendors, catalog, stubProfile, RoleSwitches.NONE);
    }

    public ModelResolver(ModelProperties properties, VendorAvailability vendors, ModelCatalog catalog,
            boolean stubProfile, RoleSwitches runtimeSwitches) {
        this.properties = properties;
        this.vendors = vendors;
        this.catalog = catalog;
        this.stubProfile = stubProfile;
        this.runtimeSwitches = runtimeSwitches;
    }

    /**
     * The switch that applies to a role now: the owner's runtime switch, else the configured one
     * ({@code personal-library.models.roles.<role>}), else empty (the prompt or decision file's own request).
     */
    public Optional<RoleSwitch> roleSwitch(ModelRole role) {
        Optional<ModelProperties.Choice> runtime = runtimeSwitches.runtime(role);
        if (runtime.isPresent()) {
            return Optional.of(new RoleSwitch(runtime.get().vendor(), runtime.get().model(), RoleSwitch.RUNTIME));
        }
        ModelProperties.Choice configured = properties.roles().get(role.key());
        if (configured != null && configured.vendor() != null) {
            return Optional.of(new RoleSwitch(configured.vendor(), configured.model(), RoleSwitch.CONFIGURATION));
        }
        return Optional.empty();
    }

    /** A role switch and where it comes from ({@link #RUNTIME}: the owner set it in Settings). */
    public record RoleSwitch(String vendor, String model, String source) {
        public static final String RUNTIME = "runtime";
        public static final String CONFIGURATION = "configuration";
    }

    /**
     * @param requestedVendor vendor named by the prompt file (or the embedding configuration)
     * @param requestedModel  model named there
     */
    public ResolvedModel resolve(ModelRole role, String requestedVendor, String requestedModel,
            ModelOverride override) {
        String vendor = requestedVendor;
        String model = requestedModel;
        String source = "prompt";

        Optional<RoleSwitch> roleSwitch = roleSwitch(role);
        if (roleSwitch.isPresent()) {
            vendor = roleSwitch.get().vendor();
            model = roleSwitch.get().model();
            source = "role-switch";
        }
        ModelOverride ov = override == null ? ModelOverride.NONE : override;
        if (ov.vendor() != null) {
            vendor = ov.vendor();
            model = ov.model() != null ? ov.model() : catalog.defaultModel(vendor, role).orElseThrow(
                    () -> new ModelException(HttpStatus.BAD_REQUEST, "MODEL_NOT_IN_CATALOG",
                            "Vendor " + ov.vendor() + " has no catalog model for the " + role.key() + " role"));
            source = "override";
        } else if (ov.model() != null) {
            model = ov.model();
            source = "override";
        }

        if (!vendors.known(vendor)) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_VENDOR_UNKNOWN", "Unknown vendor: " + vendor);
        }
        if (stubProfile && !"stub".equals(vendor)) {
            return new ResolvedModel(vendor, model, "stub", "stub", source, "stub model profile");
        }
        if (!vendors.serves(vendor, role)) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_ROLE_UNSUPPORTED",
                    "Vendor " + vendor + " does not serve the " + role.key() + " role");
        }
        if (vendors.hasCredentials(vendor)) {
            return new ResolvedModel(vendor, model, vendor, model, source, null);
        }
        if (properties.strictVendors()) {
            throw ModelException.unavailable("Vendor " + vendor + " has no API key and strict-vendors is on");
        }
        ModelProperties.Choice substitute = properties.substitutions().get(vendor);
        if (substitute == null) {
            throw ModelException.unavailable("Vendor " + vendor + " has no API key and no substitution is configured");
        }
        if (!vendors.known(substitute.vendor()) || !vendors.serves(substitute.vendor(), role)
                || !vendors.hasCredentials(substitute.vendor())) {
            throw ModelException.unavailable("Vendor " + vendor + " has no API key and its substitute "
                    + substitute.vendor() + "/" + substitute.model() + " is not available for the " + role.key()
                    + " role");
        }
        return new ResolvedModel(vendor, model, substitute.vendor(), substitute.model(), source,
                "no API key for " + vendor);
    }

    /** The resolver's view of the stub profile; true when every call is answered by the stub vendor. */
    public boolean stubProfile() {
        return stubProfile;
    }

    Optional<ModelProperties.Choice> substitutionFor(String vendor) {
        return Optional.ofNullable(properties.substitutions().get(vendor));
    }
}
