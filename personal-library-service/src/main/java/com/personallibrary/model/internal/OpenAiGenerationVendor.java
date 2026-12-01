package com.personallibrary.model.internal;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;

import com.openai.core.ObjectMappers;
import com.openai.models.completions.CompletionUsage;

/** OpenAI chat completions through Spring AI's {@link OpenAiChatModel}, built from the configured key only. */
final class OpenAiGenerationVendor extends SpringAiGenerationVendor {

    static final String KEY = "openai";

    private final OpenAiChatModel chatModel;

    OpenAiGenerationVendor(String apiKey, String baseUrl, Duration timeout, int maxRetries) {
        OpenAiChatOptions.Builder defaults = OpenAiChatOptions.builder().apiKey(apiKey).timeout(timeout)
                .maxRetries(maxRetries);
        if (baseUrl != null && !baseUrl.isBlank()) {
            defaults.baseUrl(baseUrl);
        }
        this.chatModel = OpenAiChatModel.builder().options(defaults.build())
                .httpClientBuilderCustomizer(http -> http.interceptor(OkHttpCapture.INSTANCE)
                        .interceptor(new OkHttpNoRedirect("openai"))).build();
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
        OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder().model(request.model())
                .customHeaders(captureHeaders);
        if (request.maxTokens() != null) {
            builder.maxCompletionTokens(request.maxTokens());
        }
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        if (request.effort() != null) {
            builder.reasoningEffort(request.effort().key());
        }
        if (request.outputSchemaJson() != null) {
            builder.outputSchema(request.outputSchemaJson());
        }
        if (stream) {
            builder.streamUsage(true);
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
        if (nativeUsage instanceof CompletionUsage usage) {
            return usage.completionTokensDetails().flatMap(d -> d.reasoningTokens()).map(Long::intValue)
                    .orElse(null);
        }
        return null;
    }
}
