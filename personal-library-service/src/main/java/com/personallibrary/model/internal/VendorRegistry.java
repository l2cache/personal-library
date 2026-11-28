package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.VendorProperties;

/**
 * The vendors of this installation and the roles each one serves. Clients are built only for vendors whose API key is
 * configured; building a client never contacts the vendor, so a missing or wrong key cannot break startup.
 */
@Component
public class VendorRegistry implements ModelResolver.VendorAvailability {

    /** @param implemented the vendor has an adapter for the role; @param available it can be called right now */
    public record RoleStatus(ModelRole role, boolean available) {
    }

    public record VendorStatus(String key, boolean credentialsPresent, List<RoleStatus> roles) {
    }

    private final Map<String, GenerationVendor> generation = new LinkedHashMap<>();
    private final Map<String, EmbeddingVendor> embeddings = new LinkedHashMap<>();
    private final Map<String, Boolean> keyPresent = new LinkedHashMap<>();

    VendorRegistry(VendorProperties properties, StubVendor stub) {
        VendorProperties.Vendor anthropic = properties.anthropic();
        VendorProperties.Vendor openai = properties.openai();
        keyPresent.put(AnthropicGenerationVendor.KEY, anthropic.hasKey());
        keyPresent.put(OpenAiGenerationVendor.KEY, openai.hasKey());
        keyPresent.put(StubVendor.KEY, true);
        if (anthropic.hasKey()) {
            generation.put(AnthropicGenerationVendor.KEY, new AnthropicGenerationVendor(anthropic.apiKey(),
                    anthropic.baseUrl(), anthropic.timeout(), anthropic.maxRetries()));
        }
        if (openai.hasKey()) {
            generation.put(OpenAiGenerationVendor.KEY, new OpenAiGenerationVendor(openai.apiKey(), openai.baseUrl(),
                    openai.timeout(), openai.maxRetries()));
            embeddings.put(OpenAiGenerationVendor.KEY, new OpenAiEmbeddingVendor(openai.apiKey(), openai.baseUrl(),
                    openai.timeout(), openai.maxRetries()));
        }
        generation.put(StubVendor.KEY, stub);
        embeddings.put(StubVendor.KEY, stub);
    }

    /** Roles with an adapter, independent of credentials. */
    private static Map<String, Set<ModelRole>> adapters() {
        return Map.of(
                AnthropicGenerationVendor.KEY, Set.of(ModelRole.GENERATION),
                OpenAiGenerationVendor.KEY, Set.of(ModelRole.GENERATION, ModelRole.EMBEDDINGS),
                StubVendor.KEY, Set.of(ModelRole.GENERATION, ModelRole.EMBEDDINGS));
    }

    @Override
    public boolean known(String vendor) {
        return adapters().containsKey(vendor);
    }

    @Override
    public boolean serves(String vendor, ModelRole role) {
        return adapters().getOrDefault(vendor, Set.of()).contains(role);
    }

    @Override
    public boolean hasCredentials(String vendor) {
        return keyPresent.getOrDefault(vendor, false);
    }

    public List<VendorStatus> status() {
        List<VendorStatus> result = new ArrayList<>();
        for (String key : List.of(AnthropicGenerationVendor.KEY, OpenAiGenerationVendor.KEY, StubVendor.KEY)) {
            Map<ModelRole, Boolean> roles = new EnumMap<>(ModelRole.class);
            for (ModelRole role : adapters().get(key)) {
                roles.put(role, hasCredentials(key));
            }
            result.add(new VendorStatus(key, hasCredentials(key),
                    roles.entrySet().stream().map(e -> new RoleStatus(e.getKey(), e.getValue())).toList()));
        }
        return result;
    }

    GenerationVendor generation(String vendor) {
        GenerationVendor v = generation.get(vendor);
        if (v == null) {
            throw new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE",
                    "No generation client for vendor " + vendor);
        }
        return v;
    }

    EmbeddingVendor embeddings(String vendor) {
        EmbeddingVendor v = embeddings.get(vendor);
        if (v == null) {
            throw new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE",
                    "No embedding client for vendor " + vendor);
        }
        return v;
    }
}
