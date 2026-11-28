package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.TokenUsage;

/**
 * Shared behaviour of the vendors that are Spring AI {@link ChatModel}s: message building, tool rounds, streaming
 * aggregation and mapping of the response. Subclasses translate the request into their vendor's chat options.
 */
abstract class SpringAiGenerationVendor implements GenerationVendor {

    /** Counts tool rounds and invocations of one request so the round limit can be enforced. */
    static final class ToolRounds {
        final int max;
        int rounds;
        final List<Map<String, Object>> invocations = new ArrayList<>();

        ToolRounds(int max) {
            this.max = max;
        }

        boolean exhausted() {
            return rounds > max;
        }
    }

    /**
     * Spring AI 2.1 chat models return tool calls to the caller instead of running them, so the loop lives here.
     * The tool manager only executes the callbacks and builds the follow-up conversation.
     */
    private final ToolCallingManager toolManager = ToolCallingManager.builder().build();

    protected abstract ChatModel chatModel();

    /** Chat options of this vendor for the request; {@code tools} are the callbacks to offer, possibly empty. */
    protected abstract ChatOptions options(Request request, List<ToolCallback> tools, boolean stream);

    /** The vendor's native usage object as plain data for the call log. */
    protected abstract Object nativeUsageAsData(Object nativeUsage);

    /** Reasoning tokens from the vendor's native usage, null when not reported. */
    protected abstract Integer reasoningTokens(Object nativeUsage);

    @Override
    public Response call(Request request) {
        ToolRounds rounds = new ToolRounds(request.maxToolRounds());
        Prompt prompt = new Prompt(messages(request), options(request, callbacks(request, rounds), false));
        ChatResponse chat = chatModel().call(prompt);
        TokenUsage total = usageOf(chat.getMetadata().getUsage());
        int requests = 1;
        while (chat.hasToolCalls()) {
            rounds.rounds++;
            if (rounds.rounds > rounds.max + 2) {
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_TOOL_LOOP",
                        "The model kept calling tools after the budget was exhausted");
            }
            ToolExecutionResult executed = toolManager.executeToolCalls(prompt, chat);
            prompt = new Prompt(executed.conversationHistory(), prompt.getOptions());
            chat = chatModel().call(prompt);
            total = total.plus(usageOf(chat.getMetadata().getUsage()));
            requests++;
        }
        Response response = map(chat, rounds);
        response.raw().put("requests", requests);
        return new Response(response.text(), total, response.answeringModel(), response.finishReason(),
                response.raw());
    }

    @Override
    public Response stream(Request request, Consumer<String> sink) {
        Prompt prompt = new Prompt(messages(request), options(request, List.of(), true));
        StringBuilder text = new StringBuilder();
        AtomicReference<ChatResponse> last = new AtomicReference<>();
        AtomicReference<Usage> usage = new AtomicReference<>();
        String[] finish = new String[1];
        chatModel().stream(prompt).doOnNext(chunk -> {
            String delta = text(chunk);
            if (!delta.isEmpty()) {
                text.append(delta);
                sink.accept(delta);
            }
            last.set(chunk);
            Usage u = chunk.getMetadata() == null ? null : chunk.getMetadata().getUsage();
            if (u != null && u.getTotalTokens() != null && u.getTotalTokens() > 0) {
                usage.set(u);
            }
            if (chunk.getResult() != null && chunk.getResult().getMetadata() != null
                    && chunk.getResult().getMetadata().getFinishReason() != null) {
                finish[0] = chunk.getResult().getMetadata().getFinishReason();
            }
        }).blockLast();
        ChatResponse tail = last.get();
        String model = tail == null || tail.getMetadata() == null ? null : tail.getMetadata().getModel();
        return response(text.toString(), usage.get(), model, finish[0], tail == null ? null
                : tail.getMetadata().getId(), List.of());
    }

    private Response map(ChatResponse chat, ToolRounds rounds) {
        String finish = chat.getResult() == null || chat.getResult().getMetadata() == null ? null
                : chat.getResult().getMetadata().getFinishReason();
        return response(text(chat), chat.getMetadata().getUsage(), chat.getMetadata().getModel(), finish,
                chat.getMetadata().getId(), rounds.invocations);
    }

    private Response response(String text, Usage usage, String model, String finish, String id,
            List<Map<String, Object>> invocations) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("id", id);
        raw.put("model", model);
        raw.put("finishReason", finish);
        TokenUsage tokens = TokenUsage.NONE;
        if (usage != null) {
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("promptTokens", usage.getPromptTokens());
            u.put("completionTokens", usage.getCompletionTokens());
            u.put("cacheReadInputTokens", usage.getCacheReadInputTokens());
            u.put("cacheWriteInputTokens", usage.getCacheWriteInputTokens());
            u.put("native", nativeUsageAsData(usage.getNativeUsage()));
            raw.put("usage", u);
            tokens = new TokenUsage(usage.getPromptTokens(), usage.getCompletionTokens(),
                    toInt(usage.getCacheReadInputTokens()), toInt(usage.getCacheWriteInputTokens()),
                    reasoningTokens(usage.getNativeUsage()));
        }
        if (!invocations.isEmpty()) {
            raw.put("toolInvocations", invocations);
        }
        return new Response(text, tokens, model, finish, raw);
    }

    private TokenUsage usageOf(Usage usage) {
        return usage == null ? TokenUsage.NONE
                : new TokenUsage(usage.getPromptTokens(), usage.getCompletionTokens(),
                        toInt(usage.getCacheReadInputTokens()), toInt(usage.getCacheWriteInputTokens()),
                        reasoningTokens(usage.getNativeUsage()));
    }

    private static Integer toInt(Long value) {
        return value == null ? null : Math.toIntExact(value);
    }

    private static String text(ChatResponse chat) {
        StringBuilder sb = new StringBuilder();
        for (Generation g : chat.getResults()) {
            String t = g.getOutput() == null ? null : g.getOutput().getText();
            if (t != null) {
                sb.append(t);
            }
        }
        return sb.toString();
    }

    private static List<Message> messages(Request request) {
        List<Message> messages = new ArrayList<>();
        if (request.system() != null && !request.system().isEmpty()) {
            messages.add(new SystemMessage(request.system()));
        }
        messages.add(new UserMessage(request.user()));
        return messages;
    }

    private static List<ToolCallback> callbacks(Request request, ToolRounds rounds) {
        List<ToolCallback> callbacks = new ArrayList<>();
        for (GenerationTool tool : request.tools()) {
            ToolDefinition definition = ToolDefinition.builder().name(tool.name()).description(tool.description())
                    .inputSchema(tool.inputSchemaJson()).build();
            callbacks.add(new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() {
                    return definition;
                }

                @Override
                public String call(String toolInput) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("tool", tool.name());
                    entry.put("round", rounds.rounds);
                    entry.put("arguments", toolInput);
                    String result;
                    if (rounds.exhausted()) {
                        result = "Tool budget exhausted. Answer with what you already know.";
                        entry.put("refused", true);
                    } else {
                        result = tool.handler().apply(toolInput);
                    }
                    rounds.invocations.add(entry);
                    return result;
                }
            });
        }
        return callbacks;
    }
}
