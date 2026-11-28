package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class VendorResolutionTest {

    /** Vendors with a key; every vendor serves the roles listed in {@link #SERVES}. */
    private static final Map<String, Set<ModelRole>> SERVES = Map.of(
            "anthropic", Set.of(ModelRole.GENERATION),
            "openai", Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION, ModelRole.EMBEDDINGS),
            "typesafe", Set.of(ModelRole.CLASSIFICATION),
            "stub", Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION, ModelRole.EMBEDDINGS));

    private static ModelCatalog catalog() {
        return new ModelCatalog(new ModelProperties(Map.of(), Map.of(), false, null, null, null, List.of(
                entry("anthropic", "claude-haiku-5-5", ModelRole.GENERATION),
                entry("anthropic", "claude-opus-5-5", ModelRole.GENERATION),
                entry("openai", "gpt-5.5", ModelRole.GENERATION))));
    }

    private static ModelProperties.CatalogEntry entry(String vendor, String model, ModelRole role) {
        return new ModelProperties.CatalogEntry(vendor, model, List.of(role), false, List.of(), false, null, false,
                false, null, false);
    }

    private static ModelResolver resolver(Set<String> withKeys, Map<String, ModelProperties.Choice> roles,
            boolean strict, boolean stubProfile) {
        ModelProperties properties = new ModelProperties(roles, Map.of(
                "anthropic", new ModelProperties.Choice("openai", "gpt-5.5"),
                "typesafe", new ModelProperties.Choice("openai", "gpt-6-luna")), strict, null, null, null, List.of());
        ModelResolver.VendorAvailability availability = new ModelResolver.VendorAvailability() {
            @Override
            public boolean known(String vendor) {
                return SERVES.containsKey(vendor);
            }

            @Override
            public boolean serves(String vendor, ModelRole role) {
                return SERVES.getOrDefault(vendor, Set.of()).contains(role);
            }

            @Override
            public boolean hasCredentials(String vendor) {
                return withKeys.contains(vendor) || vendor.equals("stub");
            }
        };
        return new ModelResolver(properties, availability, catalog(), stubProfile);
    }

    private static ModelResolver resolver(Set<String> withKeys) {
        return resolver(withKeys, Map.of(), false, false);
    }

    @Test
    void requestedVendorWithKeyIsUsedAsIs() {
        ResolvedModel r = resolver(Set.of("anthropic")).resolve(ModelRole.GENERATION, "anthropic",
                "claude-opus-5-5", ModelOverride.NONE);

        assertThat(r.vendor()).isEqualTo("anthropic");
        assertThat(r.model()).isEqualTo("claude-opus-5-5");
        assertThat(r.substituted()).isFalse();
        assertThat(r.source()).isEqualTo("prompt");
    }

    @Test
    void overrideBeatsRoleSwitchBeatsPromptFrontmatter() {
        var roles = Map.of("generation", new ModelProperties.Choice("openai", "gpt-5.5"));
        ModelResolver resolver = resolver(Set.of("anthropic", "openai"), roles, false, false);

        ResolvedModel roleSwitch = resolver.resolve(ModelRole.GENERATION, "anthropic", "claude-opus-5-5",
                ModelOverride.NONE);
        ResolvedModel override = resolver.resolve(ModelRole.GENERATION, "anthropic", "claude-opus-5-5",
                ModelOverride.model("anthropic", "claude-haiku-5-5"));

        assertThat(roleSwitch.vendor()).isEqualTo("openai");
        assertThat(roleSwitch.source()).isEqualTo("role-switch");
        assertThat(override.vendor()).isEqualTo("anthropic");
        assertThat(override.model()).isEqualTo("claude-haiku-5-5");
        assertThat(override.source()).isEqualTo("override");
    }

    @Test
    void vendorOnlyOverrideTakesTheFirstCatalogModelOfTheRole() {
        ResolvedModel r = resolver(Set.of("anthropic")).resolve(ModelRole.GENERATION, "openai", "gpt-5.5",
                new ModelOverride("anthropic", null, null, null, null));

        assertThat(r.model()).isEqualTo("claude-haiku-5-5");
    }

    @Test
    void absentKeySubstitutesAndRecordsTheRequest() {
        ResolvedModel r = resolver(Set.of("openai")).resolve(ModelRole.GENERATION, "anthropic",
                "claude-opus-5-5", ModelOverride.NONE);

        assertThat(r.vendorRequested()).isEqualTo("anthropic");
        assertThat(r.modelRequested()).isEqualTo("claude-opus-5-5");
        assertThat(r.vendor()).isEqualTo("openai");
        assertThat(r.model()).isEqualTo("gpt-5.5");
        assertThat(r.substitutionReason()).contains("anthropic");
    }

    @Test
    void presentKeyIsNeverSubstitutedEvenWhenTheSubstituteIsAvailable() {
        // A rejected key (401) is only discovered at call time; the resolver must keep the vendor so the call fails.
        ResolvedModel r = resolver(Set.of("anthropic", "openai")).resolve(ModelRole.GENERATION, "anthropic",
                "claude-opus-5-5", ModelOverride.NONE);

        assertThat(r.substituted()).isFalse();
    }

    @Test
    void strictModeFailsInsteadOfSubstituting() {
        ModelResolver strict = resolver(Set.of("openai"), Map.of(), true, false);

        assertThatThrownBy(() -> strict.resolve(ModelRole.GENERATION, "anthropic", "claude-opus-5-5",
                ModelOverride.NONE)).isInstanceOf(ModelException.class).hasMessageContaining("strict-vendors");
    }

    @Test
    void failsWhenTheSubstituteHasNoKeyEither() {
        assertThatThrownBy(() -> resolver(Set.of()).resolve(ModelRole.GENERATION, "anthropic", "claude-opus-5-5",
                ModelOverride.NONE)).isInstanceOf(ModelException.class).hasMessageContaining("substitute");
    }

    @Test
    void substituteMustServeTheRole() {
        // typesafe is configured to be replaced by openai for classification; anthropic has no classification role
        assertThatThrownBy(() -> resolver(Set.of("openai")).resolve(ModelRole.CLASSIFICATION, "anthropic", "x",
                ModelOverride.NONE)).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("MODEL_ROLE_UNSUPPORTED");
    }

    @Test
    void resolutionIsGenericAcrossRoles() {
        ResolvedModel r = resolver(Set.of("openai")).resolve(ModelRole.CLASSIFICATION, "typesafe", "jev-1.14.0",
                ModelOverride.NONE);

        assertThat(r.vendor()).isEqualTo("openai");
        assertThat(r.model()).isEqualTo("gpt-6-luna");
        assertThat(resolver(Set.of("typesafe", "openai")).resolve(ModelRole.CLASSIFICATION, "typesafe",
                "jev-1.14.0", ModelOverride.NONE).vendor()).isEqualTo("typesafe");
    }

    @Test
    void stubProfileAnswersEverythingWithTheStubAndKeepsTheRequest() {
        ModelResolver stub = resolver(Set.of("anthropic"), Map.of(), false, true);

        ResolvedModel r = stub.resolve(ModelRole.GENERATION, "anthropic", "claude-opus-5-5", ModelOverride.NONE);

        assertThat(r.vendor()).isEqualTo("stub");
        assertThat(r.vendorRequested()).isEqualTo("anthropic");
        assertThat(r.modelRequested()).isEqualTo("claude-opus-5-5");
        assertThat(r.substituted()).isTrue();
    }

    @Test
    void unknownVendorIsRejected() {
        assertThatThrownBy(() -> resolver(Set.of()).resolve(ModelRole.GENERATION, "nobody", "x",
                ModelOverride.NONE)).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("MODEL_VENDOR_UNKNOWN");
    }
}
