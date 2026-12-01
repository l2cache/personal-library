package com.personallibrary.model.internal;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.tool.ToolCallback;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.OutputConfig;

/** Anthropic through Spring AI's {@link AnthropicChatModel}, built from the configured key only. */
@SuppressWarnings("removal") // temperature() is deprecated for removal in Spring AI 2.1 but is still sent when allowed
final class AnthropicGenerationVendor extends SpringAiGenerationVendor {

    static final String KEY = "anthropic";

    private final AnthropicChatModel chatModel;

    AnthropicGenerationVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries) {
        AnthropicChatOptions.Builder defaults = AnthropicChatOptions.builder().apiKey(apiKey).timeout(timeout)
                .maxRetries(maxRetries);
        if (baseUrl != null && !baseUrl.isBlank()) {
            defaults.baseUrl(baseUrl);
        }
        this.chatModel = AnthropicChatModel.builder().options(defaults.build())
                .httpClientBuilderCustomizer(http -> http.interceptor(OkHttpCapture.INSTANCE)
                        .interceptor(new OkHttpNoRedirect("anthropic"))).build();
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    protected ChatModel chatModel() {
        return chatModel;
    }

    @Override
    protected ChatOptions options(Request request, List<ToolCallback> tools, boolean stream,
            Map<String, String> captureHeaders) {
        AnthropicChatOptions.Builder builder = AnthropicChatOptions.builder().model(request.model())
                .httpHeaders(captureHeaders);
        if (request.maxTokens() != null) {
            builder.maxTokens(request.maxTokens());
        }
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        if (request.effort() != null) {
            builder.effort(OutputConfig.Effort.of(request.effort().key()));
        }
        if (request.outputSchemaJson() != null) {
            builder.outputSchema(request.outputSchemaJson());
        }
        if (!tools.isEmpty()) {
            builder.toolCallbacks(tools);
        }
        return builder.build();
    }

    @Override
    protected Object nativeUsageAsData(Object nativeUsage) {
        if (nativeUsage == null) {
            return null;
        }
        try {
            return ObjectMappers.jsonMapper().convertValue(nativeUsage, Object.class);
        } catch (RuntimeException e) {
            return nativeUsage.toString();
        }
    }

    @Override
    protected Integer reasoningTokens(Object nativeUsage) {
        return null; // Anthropic counts thinking tokens inside output_tokens
    }
}
