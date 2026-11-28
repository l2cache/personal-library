package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Which vendor answers a classification decision: TypeSafe by request, OpenAI as substitute or by role switch. */
class ClassificationVendorResolutionTest {

    private static final Map<String, Set<ModelRole>> SERVES = Map.of(
            "anthropic", Set.of(ModelRole.GENERATION),
            "openai", Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION, ModelRole.EMBEDDINGS),
            "typesafe", Set.of(ModelRole.CLASSIFICATION),
            "stub", Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION, ModelRole.EMBEDDINGS));

    private static ModelCatalog catalog() {
        return new ModelCatalog(new ModelProperties(Map.of(), Map.of(), false, null, null, null, List.of(
                entry("typesafe", "jev-1.14.0"), entry("typesafe", "jev-latest"), entry("openai", "gpt-6-luna"))));
    }

    private static ModelProperties.CatalogEntry entry(String vendor, String model) {
        return new ModelProperties.CatalogEntry(vendor, model, List.of(ModelRole.CLASSIFICATION), false, List.of(),
                false, null, false, false, null, false);
    }

    private static ModelResolver resolver(Set<String> withKeys, Map<String, ModelProperties.Choice> roles,
            boolean strict, boolean stubProfile) {
        ModelProperties properties = new ModelProperties(roles,
                Map.of("typesafe", new ModelProperties.Choice("openai", "gpt-6-luna")), strict, null, null, null,
                List.of());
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

    private static ResolvedModel resolve(ModelResolver resolver) {
        return resolver.resolve(ModelRole.CLASSIFICATION, "typesafe", "jev-1.14.0", ModelOverride.NONE);
    }

    @Test
    void typesafeKeyPresentUsesTheRequestedPinnedModel() {
        ResolvedModel r = resolve(resolver(Set.of("typesafe", "openai"), Map.of(), false, false));

        assertThat(r.vendor()).isEqualTo("typesafe");
        assertThat(r.model()).isEqualTo("jev-1.14.0");
        assertThat(r.substituted()).isFalse();
    }

    @Test
    void typesafeKeyAbsentSubstitutesOpenAiLuna() {
        ResolvedModel r = resolve(resolver(Set.of("openai"), Map.of(), false, false));

        assertThat(r.vendorRequested()).isEqualTo("typesafe");
        assertThat(r.modelRequested()).isEqualTo("jev-1.14.0");
        assertThat(r.vendor()).isEqualTo("openai");
        assertThat(r.model()).isEqualTo("gpt-6-luna");
        assertThat(r.substituted()).isTrue();
    }

    @Test
    void roleSwitchSendsEveryClassificationDecisionToOpenAi() {
        var roles = Map.of("classification", new ModelProperties.Choice("openai", "gpt-6-luna"));

        ResolvedModel r = resolve(resolver(Set.of("typesafe", "openai"), roles, false, false));

        assertThat(r.vendor()).isEqualTo("openai");
        assertThat(r.model()).isEqualTo("gpt-6-luna");
        assertThat(r.source()).isEqualTo("role-switch");
        assertThat(r.vendorRequested()).as("the log still shows what the role switch requested").isEqualTo("openai");
    }

    @Test
    void overrideSelectsAnotherCatalogModelOfTheVendor() {
        ResolvedModel r = resolver(Set.of("typesafe"), Map.of(), false, false).resolve(ModelRole.CLASSIFICATION,
                "typesafe", "jev-1.14.0", ModelOverride.model("typesafe", "jev-latest"));

        assertThat(r.model()).isEqualTo("jev-latest");
        assertThat(r.source()).isEqualTo("override");
    }

    @Test
    void strictModeFailsInsteadOfSubstituting() {
        assertThatThrownBy(() -> resolve(resolver(Set.of("openai"), Map.of(), true, false)))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("MODEL_VENDOR_UNAVAILABLE");
    }

    @Test
    void noSubstituteKeyMeansUnavailable() {
        assertThatThrownBy(() -> resolve(resolver(Set.of(), Map.of(), false, false)))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("MODEL_VENDOR_UNAVAILABLE");
    }

    @Test
    void aVendorWithoutAClassificationAdapterIsRejected() {
        assertThatThrownBy(() -> resolver(Set.of("anthropic"), Map.of(), false, false)
                .resolve(ModelRole.CLASSIFICATION, "anthropic", "claude-haiku-5-5", ModelOverride.NONE))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("MODEL_ROLE_UNSUPPORTED");
    }

    @Test
    void stubProfileAnswersEverythingButRecordsTheRequest() {
        ResolvedModel r = resolve(resolver(Set.of(), Map.of(), false, true));

        assertThat(r.vendor()).isEqualTo("stub");
        assertThat(r.vendorRequested()).isEqualTo("typesafe");
        assertThat(r.modelRequested()).isEqualTo("jev-1.14.0");
    }
}
