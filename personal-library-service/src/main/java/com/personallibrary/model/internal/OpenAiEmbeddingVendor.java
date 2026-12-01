package com.personallibrary.model.internal;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.TokenUsage;

/** OpenAI embeddings through Spring AI's {@link OpenAiEmbeddingModel}. */
final class OpenAiEmbeddingVendor implements EmbeddingVendor {

    private final OpenAiEmbeddingModel model;

    OpenAiEmbeddingVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries) {
        OpenAiEmbeddingOptions.Builder defaults = OpenAiEmbeddingOptions.builder().apiKey(apiKey).timeout(timeout)
                .maxRetries(maxRetries);
        if (baseUrl != null && !baseUrl.isBlank()) {
            defaults.baseUrl(baseUrl);
        }
        this.model = OpenAiEmbeddingModel.builder().options(defaults.build())
                .httpClientBuilderCustomizer(http -> http.interceptor(OkHttpCapture.INSTANCE)
                        .interceptor(new OkHttpNoRedirect("openai"))).build();
    }

    @Override
    public String key() {
        return OpenAiGenerationVendor.KEY;
    }

    @Override
    public Response embed(String modelName, Integer dimensions, List<String> texts,
            EmbeddingGateway.Purpose purpose) {
        OpenAiEmbeddingOptions.Builder options = OpenAiEmbeddingOptions.builder().model(modelName);
        if (dimensions != null) {
            options.dimensions(dimensions);
        }
        RawExchange exchange = new RawExchange().withoutMedia();
        EmbeddingResponse response;
        try {
            response = ScopedValue.where(RawExchange.CURRENT, exchange)
                    .call(() -> model.call(new EmbeddingRequest(texts, options.build())));
        } catch (RuntimeException e) {
            if (exchange.isEmpty()) {
                throw e;
            }
            throw new VendorFailure(e, exchange.asCallResponse(null));
        }
        List<float[]> vectors = response.getResults().stream().map(e -> e.getOutput()).toList();
        Usage usage = response.getMetadata().getUsage();
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("model", response.getMetadata().getModel());
        raw.put("count", vectors.size());
        raw.put("dimensions", vectors.isEmpty() ? 0 : vectors.get(0).length);
        TokenUsage tokens = usage == null ? TokenUsage.NONE
                : new TokenUsage(usage.getPromptTokens(), null, null, null, null);
        return new Response(vectors, vectors.isEmpty() ? 0 : vectors.get(0).length, tokens,
                response.getMetadata().getModel(), exchange.asCallResponse(raw));
    }
}
