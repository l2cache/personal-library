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
import com.personallibrary.model.DecisionProperties;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.RawCaptureProperties;
import com.personallibrary.model.VendorProperties;

/**
 * The vendors of this installation and the roles each one serves. Clients are built only for vendors whose API key is
 * configured; building a client never contacts the vendor, so a missing or wrong key cannot break startup.
 */
@Component
class VendorRegistry implements ModelResolver.VendorAvailability {

    /** @param implemented the vendor has an adapter for the role; @param available it can be called right now */
    record RoleStatus(ModelRole role, boolean available) {
    }

    record VendorStatus(String key, boolean credentialsPresent, List<RoleStatus> roles) {
    }

    private final Map<String, GenerationVendor> generation = new LinkedHashMap<>();
    private final Map<String, EmbeddingVendor> embeddings = new LinkedHashMap<>();
    private final Map<String, DecisionVendor> decisions = new LinkedHashMap<>();
    private final Map<String, RerankVendor> rerankers = new LinkedHashMap<>();
    private final Map<String, Boolean> keyPresent = new LinkedHashMap<>();

    VendorRegistry(VendorProperties properties, DecisionProperties decision, StubVendor stub,
            StubDecisionVendor stubDecisions, RawCaptureProperties rawCapture) {
        RawExchange.configure(rawCapture.maxBody().toBytes());
        VendorProperties.Vendor anthropic = properties.anthropic();
        VendorProperties.Vendor openai = properties.openai();
        VendorProperties.Vendor typesafe = properties.typesafe();
        VendorProperties.Vendor voyage = properties.voyage();
        keyPresent.put(VoyageEmbeddingVendor.KEY, voyage.hasKey());
        keyPresent.put(TypeSafeDecisionVendor.KEY, typesafe.hasKey());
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
        if (openai.hasKey()) {
            decisions.put(OpenAiDecisionVendor.KEY, new OpenAiDecisionVendor(openai.apiKey(), openai.baseUrl(),
                    openai.maxConcurrency(), decision));
        }
        if (typesafe.hasKey()) {
            decisions.put(TypeSafeDecisionVendor.KEY, new TypeSafeDecisionVendor(typesafe.apiKey(),
                    typesafe.baseUrl(), typesafe.maxConcurrency(), decision));
        }
        if (voyage.hasKey()) {
            embeddings.put(VoyageEmbeddingVendor.KEY, new VoyageEmbeddingVendor(voyage.apiKey(), voyage.baseUrl(),
                    voyage.timeout(), voyage.maxRetries(), java.time.Duration.ofSeconds(2),
                    voyage.tokensPerMinute()));
        }
        if (voyage.hasKey()) {
            rerankers.put(VoyageRerankVendor.KEY, new VoyageRerankVendor(voyage.apiKey(), voyage.baseUrl(),
                    voyage.timeout()));
        }
        rerankers.put(StubVendor.KEY, stub);
        decisions.put(StubVendor.KEY, stubDecisions);
        generation.put(StubVendor.KEY, stub);
        embeddings.put(StubVendor.KEY, stub);
    }

    /** Roles with an adapter, independent of credentials. */
    private static Map<String, Set<ModelRole>> adapters() {
        return Map.of(
                AnthropicGenerationVendor.KEY, Set.of(ModelRole.GENERATION),
                OpenAiGenerationVendor.KEY, Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION,
                        ModelRole.EMBEDDINGS),
                TypeSafeDecisionVendor.KEY, Set.of(ModelRole.CLASSIFICATION),
                VoyageEmbeddingVendor.KEY, Set.of(ModelRole.EMBEDDINGS, ModelRole.RERANKING),
                StubVendor.KEY, Set.of(ModelRole.GENERATION, ModelRole.CLASSIFICATION, ModelRole.EMBEDDINGS,
                        ModelRole.RERANKING));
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

    List<VendorStatus> status() {
        List<VendorStatus> result = new ArrayList<>();
        for (String key : List.of(AnthropicGenerationVendor.KEY, OpenAiGenerationVendor.KEY,
                TypeSafeDecisionVendor.KEY, VoyageEmbeddingVendor.KEY, StubVendor.KEY)) {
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

    DecisionVendor decisions(String vendor) {
        DecisionVendor v = decisions.get(vendor);
        if (v == null) {
            throw new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE",
                    "No decision client for vendor " + vendor);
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

    RerankVendor rerank(String vendor) {
        RerankVendor v = rerankers.get(vendor);
        if (v == null) {
            throw new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_VENDOR_UNAVAILABLE",
                    "No rerank client for vendor " + vendor);
        }
        return v;
    }
}
