package com.personallibrary.model.web;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.Effort;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.internal.VendorRegistry;

import io.swagger.v3.oas.annotations.media.Schema;

/** Which vendors and models are available, and a button-sized test call. */
@RestController
@RequestMapping(path = "/api/models", produces = MediaType.APPLICATION_JSON_VALUE)
class ModelsController {

    record ModelRoleView(String role, boolean available) {
    }

    record ModelVendorView(String key, boolean credentialsPresent, List<ModelRoleView> roles) {
    }

    record ModelRoleSwitchView(String role, String vendor, String model) {
    }

    /**
     * @param active true while the substitution takes effect: the requested vendor has no credentials
     */
    record ModelSubstitutionView(String vendor, String substituteVendor, String substituteModel, boolean active) {
    }

    record ModelCatalogView(String vendor, String model, List<String> roles, boolean supportsEffort,
            List<String> effortLevels, boolean supportsTemperature, @Schema(nullable = true) Integer contextWindow,
            boolean structuredOutput, boolean tools, @Schema(nullable = true) Integer dimensions) {
    }

    record ModelsOverview(String profile, boolean strictVendors, List<ModelVendorView> vendors,
            List<ModelRoleSwitchView> roleSwitches, List<ModelSubstitutionView> substitutions, List<ModelCatalogView> models) {
    }

    /** @param vendor requested vendor; model defaults to the vendor's first catalog model */
    record ModelTestRequest(@Schema(nullable = true) String role, @Schema(nullable = true) String vendor,
            @Schema(nullable = true) String model) {
    }

    record ModelTestResult(boolean ok, @Schema(nullable = true) UUID callId, @Schema(nullable = true) String vendorRequested,
            @Schema(nullable = true) String modelRequested, @Schema(nullable = true) String vendor,
            @Schema(nullable = true) String model, boolean substituted, @Schema(nullable = true) String text,
            @Schema(nullable = true) Integer inputTokens, @Schema(nullable = true) Integer outputTokens,
            @Schema(nullable = true) Long latencyMs, @Schema(nullable = true) Integer promptVersion,
            @Schema(nullable = true) String errorCode, @Schema(nullable = true) String error) {
    }

    private final VendorRegistry vendors;
    private final ModelProperties properties;
    private final ModelCatalog catalog;
    private final ModelResolver resolver;
    private final GenerationGateway generation;

    ModelsController(VendorRegistry vendors, ModelProperties properties, ModelCatalog catalog,
            ModelResolver resolver, GenerationGateway generation) {
        this.vendors = vendors;
        this.properties = properties;
        this.catalog = catalog;
        this.resolver = resolver;
        this.generation = generation;
    }

    @GetMapping
    ModelsOverview overview(@org.springframework.beans.factory.annotation.Value("${personal-library.model-profile:default}")
            String profile) {
        List<ModelVendorView> vendorViews = vendors.status().stream()
                .map(v -> new ModelVendorView(v.key(), v.credentialsPresent(),
                        v.roles().stream().map(r -> new ModelRoleView(r.role().key(), r.available())).toList()))
                .toList();
        List<ModelRoleSwitchView> switches = properties.roles().entrySet().stream()
                .filter(e -> e.getValue().vendor() != null)
                .map(e -> new ModelRoleSwitchView(e.getKey(), e.getValue().vendor(), e.getValue().model())).toList();
        List<ModelSubstitutionView> substitutions = properties.substitutions().entrySet().stream()
                .map(e -> new ModelSubstitutionView(e.getKey(), e.getValue().vendor(), e.getValue().model(),
                        vendors.known(e.getKey()) && !vendors.hasCredentials(e.getKey())))
                .toList();
        List<ModelCatalogView> models = catalog.all().stream().map(ModelsController::view).toList();
        return new ModelsOverview(profile, properties.strictVendors(), vendorViews, switches, substitutions, models);
    }

    private static ModelCatalogView view(ModelCapabilities c) {
        return new ModelCatalogView(c.vendor(), c.model(), c.roles().stream().map(ModelRole::key).sorted().toList(),
                c.supportsEffort(), c.effortLevels().stream().sorted().map(Effort::key).toList(),
                c.supportsTemperature(), c.contextWindow(), c.structuredOutput(), c.tools(), c.dimensions());
    }

    @PostMapping(path = "/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    ModelTestResult test(@RequestBody ModelTestRequest request) {
        if (request.role() != null && !request.role().equals(ModelRole.GENERATION.key())) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_TEST_UNSUPPORTED",
                    "Only the generation role can be tested");
        }
        ModelOverride override = request.vendor() == null ? ModelOverride.NONE
                : ModelOverride.model(request.vendor(), request.model());
        PromptCall call = PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of("settings.test-model"))
                .withOverrides(override);
        try {
            GenerationResult r = generation.complete(call);
            return new ModelTestResult(true, r.callId(), r.model().vendorRequested(), r.model().modelRequested(),
                    r.model().vendor(), r.answeringModel() != null ? r.answeringModel() : r.model().model(),
                    r.model().substituted(), r.text(), r.usage().input(), r.usage().output(), r.latencyMs(),
                    r.promptVersion(), null, null);
        } catch (com.personallibrary.shared.ApiException e) {
            return new ModelTestResult(false, null, request.vendor(), request.model(), null, null, false, null, null,
                    null, null, null, e.code(), e.getMessage());
        }
    }
}
