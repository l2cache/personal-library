package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.springframework.ai.chat.messages.AssistantMessage;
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

    private static final tools.jackson.databind.json.JsonMapper PLAIN = tools.jackson.databind.json.JsonMapper
            .builder().build();

    protected abstract ChatModel chatModel();

    /**
     * Chat options of this vendor for the request; {@code tools} are the callbacks to offer, possibly empty.
     * {@code captureHeaders} must be sent as request headers: they tie the HTTP request to the call log exchange (the
     * HTTP interceptor removes them before the request leaves).
     */
    protected abstract ChatOptions options(Request request, List<ToolCallback> tools, boolean stream,
            Map<String, String> captureHeaders);

    /** The vendor's native usage object as plain data for the call log. */
    protected abstract Object nativeUsageAsData(Object nativeUsage);

    /** Reasoning tokens from the vendor's native usage, null when not reported. */
    protected abstract Integer reasoningTokens(Object nativeUsage);

    @Override
    public Response call(Request request) {
        RawExchange exchange = new RawExchange().withMedia(request.attachments()).open();
        try {
            return ScopedValue.where(RawExchange.CURRENT, exchange).call(() -> doCall(request, exchange));
        } catch (RuntimeException e) {
            if (exchange.isEmpty()) {
                throw e;
            }
            throw new VendorFailure(e, exchange.asCallResponse(null));
        } finally {
            exchange.close();
        }
    }

    private Response doCall(Request request, RawExchange exchange) {
        ToolRounds rounds = new ToolRounds(request.maxToolRounds());
        Prompt prompt = new Prompt(messages(request), options(request, callbacks(request, rounds), false,
                Map.of(RawExchange.HEADER, exchange.id())));
        ChatResponse chat = chatModel().call(prompt);
        TokenUsage total = usageOf(chat.getMetadata().getUsage());
        int requests = 1;
        List<Object> responses = new ArrayList<>();
        responses.add(chatData(chat));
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
            responses.add(chatData(chat));
        }
        Response response = map(chat, rounds);
        response.raw().put("requests", requests);
        // Every vendor response as returned, in order: content blocks (text, thinking, tool use), ids, usage.
        response.raw().put("responses", responses);
        // response.raw is the application's typed view; what the vendor sent and answered goes next to it.
        return new Response(response.text(), total, response.answeringModel(), response.finishReason(),
                exchange.asCallResponse(response.raw()));
    }

    @Override
    public Response stream(Request request, Consumer<String> sink) {
        RawExchange exchange = new RawExchange().withMedia(request.attachments()).open();
        try {
            return ScopedValue.where(RawExchange.CURRENT, exchange).call(() -> doStream(request, sink, exchange));
        } finally {
            exchange.close();
        }
    }

    private Response doStream(Request request, Consumer<String> sink, RawExchange exchange) {
        Prompt prompt = new Prompt(messages(request), options(request, List.of(), true,
                Map.of(RawExchange.HEADER, exchange.id())));
        StringBuilder text = new StringBuilder();
        AtomicReference<ChatResponse> last = new AtomicReference<>();
        AtomicReference<Usage> usage = new AtomicReference<>();
        String[] finish = new String[1];
        List<Object> blocks = new ArrayList<>();
        try {
            chatModel().stream(prompt).doOnNext(chunk -> {
            String delta = text(chunk);
            if (!delta.isEmpty()) {
                text.append(delta);
                sink.accept(delta);
            }
            last.set(chunk);
            if (delta.isEmpty() || chunk.hasToolCalls()) {
                blocks.add(chatData(chunk));
            }
            Usage u = chunk.getMetadata() == null ? null : chunk.getMetadata().getUsage();
            if (u != null && u.getTotalTokens() != null && u.getTotalTokens() > 0) {
                usage.set(u);
            }
            if (chunk.getResult() != null && chunk.getResult().getMetadata() != null
                    && chunk.getResult().getMetadata().getFinishReason() != null) {
                finish[0] = chunk.getResult().getMetadata().getFinishReason();
            }
            }).blockLast();
        } catch (RuntimeException e) {
            ChatResponse seen = last.get();
            String seenModel = seen == null || seen.getMetadata() == null ? null : seen.getMetadata().getModel();
            Response partial = response(text.toString(), usage.get(), seenModel, finish[0],
                    seen == null || seen.getMetadata() == null ? null : seen.getMetadata().getId(), List.of());
            partial.raw().put("interrupted", e.toString());
            partial.raw().put("blocks", blocks);
            throw new StreamInterruptedException(e, partial.usage(), seenModel,
                    exchange.asCallResponse(partial.raw()));
        }
        ChatResponse tail = last.get();
        String model = tail == null || tail.getMetadata() == null ? null : tail.getMetadata().getModel();
        Response done = response(text.toString(), usage.get(), model, finish[0], tail == null ? null
                : tail.getMetadata().getId(), List.of());
        if (!blocks.isEmpty()) {
            done.raw().put("blocks", blocks);
        }
        return new Response(done.text(), done.usage(), done.answeringModel(), done.finishReason(),
                exchange.asCallResponse(done.raw()));
    }

    /** One vendor response as plain data: id, model, usage and every generation with its text and tool calls. */
    private Map<String, Object> chatData(ChatResponse chat) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (chat.getMetadata() != null) {
            data.put("id", chat.getMetadata().getId());
            data.put("model", chat.getMetadata().getModel());
            Usage u = chat.getMetadata().getUsage();
            if (u != null) {
                Map<String, Object> usageData = new LinkedHashMap<>();
                usageData.put("promptTokens", u.getPromptTokens());
                usageData.put("completionTokens", u.getCompletionTokens());
                usageData.put("cacheReadInputTokens", u.getCacheReadInputTokens());
                usageData.put("cacheWriteInputTokens", u.getCacheWriteInputTokens());
                usageData.put("native", nativeUsageAsData(u.getNativeUsage()));
                data.put("usage", usageData);
            }
        }
        List<Object> generations = new ArrayList<>();
        for (Generation g : chat.getResults()) {
            Map<String, Object> block = new LinkedHashMap<>();
            AssistantMessage out = g.getOutput();
            if (out != null) {
                block.put("text", out.getText());
                if (out.hasToolCalls()) {
                    block.put("toolCalls", out.getToolCalls().stream().map(t -> {
                        Map<String, Object> call = new LinkedHashMap<>();
                        call.put("id", t.id());
                        call.put("type", t.type());
                        call.put("name", t.name());
                        call.put("arguments", t.arguments());
                        return call;
                    }).toList());
                }
                if (out.getMetadata() != null && !out.getMetadata().isEmpty()) {
                    block.put("properties", plain(out.getMetadata()));
                }
            }
            if (g.getMetadata() != null && g.getMetadata().getFinishReason() != null) {
                block.put("finishReason", g.getMetadata().getFinishReason());
            }
            generations.add(block);
        }
        data.put("generations", generations);
        return data;
    }

    private static Object plain(Object value) {
        try {
            return PLAIN.convertValue(value, Object.class);
        } catch (RuntimeException e) {
            return String.valueOf(value);
        }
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
        if (request.attachments().isEmpty()) {
            messages.add(new UserMessage(request.user()));
        } else {
            List<org.springframework.ai.content.Media> media = request.attachments().stream()
                    .map(a -> new org.springframework.ai.content.Media(
                            org.springframework.util.MimeTypeUtils.parseMimeType(a.mediaType()),
                            new org.springframework.core.io.ByteArrayResource(a.data())))
                    .toList();
            messages.add(UserMessage.builder().text(request.user()).media(media).build());
        }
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
                        try {
                            result = tool.handler().apply(toolInput);
                        } catch (RuntimeException e) {
                            // The model is told, and decides what to do; the round budget still bounds the loop.
                            result = "The tool failed: " + e.getClass().getSimpleName() + ": " + e.getMessage();
                            entry.put("error", e.toString());
                        }
                    }
                    entry.put("result", result);
                    rounds.invocations.add(entry);
                    return result;
                }
            });
        }
        return callbacks;
    }
}
