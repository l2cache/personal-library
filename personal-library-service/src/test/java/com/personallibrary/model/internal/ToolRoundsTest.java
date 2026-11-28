package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;

import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.TokenUsage;

/** The tool loop of {@link SpringAiGenerationVendor} against a scripted chat model (no network). */
class ToolRoundsTest {

    /** Asks for the tool until it sees a tool result that says the budget is exhausted, then answers. */
    private static final class ScriptedModel implements ChatModel {
        final List<Prompt> prompts = new ArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            boolean exhausted = prompt.getInstructions().stream().anyMatch(m -> m instanceof ToolResponseMessage t
                    && t.getResponses().stream().anyMatch(r -> r.responseData().contains("budget exhausted")));
            AssistantMessage message = exhausted ? new AssistantMessage("final answer")
                    : AssistantMessage.builder().content("")
                            .toolCalls(List.of(new AssistantMessage.ToolCall("id" + prompts.size(), "function",
                                    "search", "{\"q\":\"" + prompts.size() + "\"}")))
                            .build();
            ChatResponseMetadata metadata = ChatResponseMetadata.builder().model("scripted")
                    .usage(new DefaultUsage(10, 2)).build();
            return new ChatResponse(List.of(new Generation(message)), metadata);
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return ToolCallingChatOptions.builder().build();
        }
    }

    private static final class ScriptedVendor extends SpringAiGenerationVendor {
        final ScriptedModel model = new ScriptedModel();

        @Override
        public String key() {
            return "scripted";
        }

        @Override
        protected ChatModel chatModel() {
            return model;
        }

        @Override
        protected ChatOptions options(Request request, List<ToolCallback> tools, boolean stream,
                Map<String, String> captureHeaders) {
            return ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        }

        @Override
        protected Object nativeUsageAsData(Object nativeUsage) {
            return null;
        }

        @Override
        protected Integer reasoningTokens(Object nativeUsage) {
            return null;
        }
    }

    @Test
    void toolResultsStopAfterTheRoundBudgetAndTheModelThenAnswers() {
        ScriptedVendor vendor = new ScriptedVendor();
        AtomicInteger handled = new AtomicInteger();
        GenerationTool tool = new GenerationTool("search", "search", "{\"type\":\"object\"}", args -> {
            handled.incrementAndGet();
            return "result";
        });

        GenerationVendor.Response response = vendor.call(new GenerationVendor.Request("p", Map.of(), "m", "", "go",
                100, null, null, null, List.of(tool), 2));

        assertThat(response.text()).isEqualTo("final answer");
        assertThat(handled).hasValue(2);                      // rounds 1 and 2 ran the handler, round 3 was refused
        assertThat(vendor.model.prompts).hasSize(4);          // initial request + one per tool round
        assertThat(mapped(response).get("requests")).isEqualTo(4);
        assertThat(response.usage()).isEqualTo(TokenUsage.of(40, 8));
        assertThat(mapped(response).get("toolInvocations").toString()).contains("refused=true");
    }

    @Test
    void aToolThatThrowsIsReportedToTheModelAndTheLoopContinuesWithTokensKept() {
        ScriptedVendor vendor = new ScriptedVendor();
        GenerationTool tool = new GenerationTool("search", "search", "{\"type\":\"object\"}", args -> {
            throw new IllegalStateException("index offline");
        });

        GenerationVendor.Response response = vendor.call(new GenerationVendor.Request("p", Map.of(), "m", "", "go",
                100, null, null, null, List.of(tool), 1));

        assertThat(response.text()).isEqualTo("final answer");
        assertThat(response.usage()).isEqualTo(TokenUsage.of(30, 6));
        String invocations = mapped(response).get("toolInvocations").toString();
        assertThat(invocations).contains("index offline").contains("The tool failed");
        // the model was shown the failure as the tool result
        assertThat(vendor.model.prompts.get(1).getInstructions().toString()).contains("The tool failed");
    }

    @Test
    void theResponseKeepsEveryVendorResponseWithItsContentBlocksAndUsage() {
        ScriptedVendor vendor = new ScriptedVendor();
        GenerationTool tool = new GenerationTool("search", "search", "{\"type\":\"object\"}", args -> "ok");

        GenerationVendor.Response response = vendor.call(new GenerationVendor.Request("p", Map.of(), "m", "", "go",
                100, null, null, null, List.of(tool), 1));

        List<?> responses = (List<?>) mapped(response).get("responses");
        assertThat(responses).hasSize(3);
        Map<?, ?> first = (Map<?, ?>) responses.get(0);
        assertThat(first.get("model")).isEqualTo("scripted");
        assertThat(first.get("usage").toString()).contains("promptTokens=10");
        assertThat(first.get("generations").toString()).contains("toolCalls").contains("name=search")
                .contains("arguments={\"q\":\"1\"}");
        assertThat(((Map<?, ?>) responses.get(2)).get("generations").toString()).contains("final answer");
    }

    @Test
    void usageSumsComponentsAndKeepsAbsentOnes() {
        TokenUsage sum = new TokenUsage(5, null, null, 2, null).plus(new TokenUsage(7, 3, null, null, null));

        assertThat(sum).isEqualTo(new TokenUsage(12, 3, null, 2, null));
    }

    /** The application's typed view of the call; the vendor's HTTP exchanges sit next to it under "exchanges". */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapped(GenerationVendor.Response response) {
        return (Map<String, Object>) response.raw().get("mapped");
    }
}
