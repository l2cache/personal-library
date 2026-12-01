package com.personallibrary.model.internal;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.personallibrary.model.Effort;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelStatus;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.ModelsOverview;

@Component
class DefaultModelStatus implements ModelStatus {

    private static final String REFERENCE_DECISION = "system/ping-decision";

    private final VendorRegistry vendors;
    private final ModelProperties properties;
    private final ModelCatalog catalog;
    private final String profile;
    private final PromptRepository prompts;
    private final ModelResolver resolver;

    DefaultModelStatus(VendorRegistry vendors, ModelProperties properties, ModelCatalog catalog,
            @Value("${personal-library.model-profile:default}") String profile, PromptRepository prompts,
            ModelResolver resolver) {
        this.prompts = prompts;
        this.resolver = resolver;
        this.vendors = vendors;
        this.properties = properties;
        this.catalog = catalog;
        this.profile = profile;
    }

    @Override
    public ModelsOverview overview() {
        List<ModelsOverview.VendorInfo> vendorViews = vendors.status().stream()
                .map(v -> new ModelsOverview.VendorInfo(v.key(), v.credentialsPresent(),
                        v.roles().stream().map(r -> new ModelsOverview.RoleAvailability(r.role().key(), r.available()))
                                .toList()))
                .toList();
        List<ModelsOverview.RoleSwitchInfo> switches = SWITCHABLE.stream()
                .flatMap(role -> resolver.roleSwitch(role).stream()
                        .map(s -> new ModelsOverview.RoleSwitchInfo(role.key(), s.vendor(), s.model(), s.source())))
                .toList();
        List<ModelsOverview.SubstitutionInfo> substitutions = properties.substitutions().entrySet().stream()
                .map(e -> new ModelsOverview.SubstitutionInfo(e.getKey(), e.getValue().vendor(),
                        e.getValue().model(), vendors.known(e.getKey()) && !vendors.hasCredentials(e.getKey())))
                .toList();
        List<ModelsOverview.CatalogModelInfo> models = catalog.all().stream().map(DefaultModelStatus::view).toList();
        return new ModelsOverview(profile, properties.strictVendors(), vendorViews, switches, substitutions, models,
                classification(), SWITCHABLE.stream().map(this::effect).toList());
    }

    private static final List<ModelRole> SWITCHABLE = List.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION);

    @Override
    public ModelProperties.Choice checkRoleSwitch(ModelRole role, String vendor, String model) {
        if (!SWITCHABLE.contains(role)) {
            throw invalid("Only the generation and classification roles can be switched");
        }
        if (vendor == null || vendor.isBlank()) {
            throw invalid("The vendor is required");
        }
        if (!vendors.known(vendor)) {
            throw invalid("Unknown vendor: " + vendor);
        }
        if (!vendors.serves(vendor, role)) {
            throw invalid("Vendor " + vendor + " does not serve the " + role.key() + " role");
        }
        String chosen = model == null || model.isBlank() ? catalog.defaultModel(vendor, role).orElse(null) : model;
        if (chosen == null || !catalog.capabilities(vendor, chosen).roles().contains(role)) {
            throw invalid("The catalog has no " + vendor + " model " + (chosen == null ? "" : chosen + " ")
                    + "for the " + role.key() + " role");
        }
        return new ModelProperties.Choice(vendor, chosen);
    }

    private static com.personallibrary.model.ModelException invalid(String message) {
        return new com.personallibrary.model.ModelException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "ROLE_SWITCH_INVALID", message);
    }

    /** The reference file of a role: what the role's calls request when nothing switches them. */
    private static String referenceFile(ModelRole role) {
        return role == ModelRole.GENERATION ? "system/ping" : REFERENCE_DECISION;
    }

    private ModelsOverview.RoleEffect effect(ModelRole role) {
        var roleSwitch = resolver.roleSwitch(role);
        String switchVendor = roleSwitch.map(ModelResolver.RoleSwitch::vendor).orElse(null);
        String switchModel = roleSwitch.map(ModelResolver.RoleSwitch::model).orElse(null);
        String switchSource = roleSwitch.map(ModelResolver.RoleSwitch::source).orElse(null);
        String fileVendor = null;
        String fileModel = null;
        try {
            PromptDocument doc = prompts.get(referenceFile(role));
            fileVendor = doc.vendor();
            fileModel = doc.model();
            ResolvedModel r = resolver.resolve(role, fileVendor, fileModel, ModelOverride.NONE);
            return new ModelsOverview.RoleEffect(role.key(), fileVendor, fileModel, switchVendor, switchModel,
                    switchSource, r.vendorRequested(), r.modelRequested(), r.vendor(), r.model(), r.substituted(),
                    r.substitutionReason(), null);
        } catch (RuntimeException e) {
            return new ModelsOverview.RoleEffect(role.key(), fileVendor, fileModel, switchVendor, switchModel,
                    switchSource, switchVendor != null ? switchVendor : fileVendor,
                    switchModel != null ? switchModel : fileModel, null, null, false, null, e.getMessage());
        }
    }

    /** Resolves the shipped ping decision, which stands for how any decision file requesting that vendor resolves. */
    private ModelsOverview.ClassificationInfo classification() {
        try {
            PromptDocument doc = prompts.get(REFERENCE_DECISION);
            ResolvedModel r = resolver.resolve(ModelRole.CLASSIFICATION, doc.vendor(), doc.model(),
                    ModelOverride.NONE);
            return new ModelsOverview.ClassificationInfo(r.vendorRequested(), r.modelRequested(), r.vendor(),
                    r.model(), r.substituted(), r.source(), null);
        } catch (RuntimeException e) {
            return new ModelsOverview.ClassificationInfo(null, null, null, null, false, null, e.getMessage());
        }
    }

    private static ModelsOverview.CatalogModelInfo view(ModelCapabilities c) {
        return new ModelsOverview.CatalogModelInfo(c.vendor(), c.model(),
                c.roles().stream().map(ModelRole::key).sorted().toList(), c.supportsEffort(),
                c.effortLevels().stream().sorted().map(Effort::key).toList(), c.supportsTemperature(),
                c.contextWindow(), c.structuredOutput(), c.tools(), c.dimensions());
    }
}
