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
        protected ChatOptions options(Request request, List<ToolCallback> tools, boolean stream) {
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
        assertThat(response.raw().get("requests")).isEqualTo(4);
        assertThat(response.usage()).isEqualTo(TokenUsage.of(40, 8));
        assertThat(response.raw().get("toolInvocations").toString()).contains("refused=true");
    }

    @Test
    void usageSumsComponentsAndKeepsAbsentOnes() {
        TokenUsage sum = new TokenUsage(5, null, null, 2, null).plus(new TokenUsage(7, 3, null, null, null));

        assertThat(sum).isEqualTo(new TokenUsage(12, 3, null, 2, null));
    }
}
