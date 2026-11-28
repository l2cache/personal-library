package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.decision.MockVendorServer;
import com.personallibrary.model.decision.MockVendorServer.Reply;

/**
 * Guards of the capture wiring, with each vendor adapter built exactly as the registry builds it and a local server
 * as the vendor. If a client were built without {@link OkHttpCapture}, the capture header would reach the vendor and
 * nothing would be captured; these tests fail then. They also cover isolation between concurrent calls and that no
 * exchange stays registered after success, error or an abandoned stream.
 */
class CaptureGuardTest {

    private static final MockVendorServer ANTHROPIC = new MockVendorServer();
    private static final MockVendorServer OPENAI = new MockVendorServer();

    private static final AnthropicGenerationVendor ANTHROPIC_VENDOR = new AnthropicGenerationVendor("test-key",
            ANTHROPIC.baseUrl(), Duration.ofSeconds(10), 0);
    private static final OpenAiGenerationVendor OPENAI_VENDOR = new OpenAiGenerationVendor("test-key",
            OPENAI.baseUrl(), Duration.ofSeconds(10), 0);
    private static final OpenAiEmbeddingVendor EMBEDDING_VENDOR = new OpenAiEmbeddingVendor("test-key",
            OPENAI.baseUrl(), Duration.ofSeconds(10), 0);

    private static final String ANTHROPIC_REPLY = """
            {"id":"msg_ID","type":"message","role":"assistant","model":"claude-haiku-5-5",
             "content":[{"type":"text","text":"pong"}],"stop_reason":"end_turn","stop_sequence":null,
             "usage":{"input_tokens":2,"output_tokens":1}}""";

    private static String openAiReply(String id) {
        return "{\"id\":\"" + id + "\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-5.5\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"pong\"},"
                + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":2,\"completion_tokens\":1,"
                + "\"total_tokens\":3}}";
    }

    private static String openAiChunk(String delta, String finish) {
        return "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-5.5\","
                + "\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + finish + "}]}\n\n";
    }

    private static final String OPENAI_STREAM = openAiChunk("{\"role\":\"assistant\",\"content\":\"po\"}", "null")
            + openAiChunk("{\"content\":\"ng\"}", "null") + openAiChunk("{}", "\"stop\"") + "data: [DONE]\n\n";

    private static GenerationVendor.Request request(String user) {
        return new GenerationVendor.Request("p", Map.of(), "m", "", user, 100, null, null, null, List.of(), 1);
    }

    @BeforeEach
    void reset() {
        ANTHROPIC.requests().clear();
        OPENAI.requests().clear();
        RawExchange.configure(0);
    }

    @AfterEach
    void nothingStaysRegisteredAndNoVendorSawTheHeader() {
        RawExchange.configure(0);
        assertThat(RawExchange.openCount()).as("registered exchanges").isZero();
        for (MockVendorServer mock : List.of(ANTHROPIC, OPENAI)) {
            for (var recorded : mock.requests()) {
                assertThat(recorded.headers().keySet()).noneMatch(n -> n.equalsIgnoreCase(RawExchange.HEADER));
            }
        }
    }

    @AfterAll
    static void stop() {
        ANTHROPIC.close();
        OPENAI.close();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> exchanges(Map<String, Object> raw) {
        return (List<Map<String, Object>>) raw.get("exchanges");
    }

    // ----- every client is built with the capture interceptor

    @Test
    void anthropicRequestIsCapturedAndNeverCarriesTheHeader() {
        ANTHROPIC.respondWith(r -> Reply.json(ANTHROPIC_REPLY));

        var blocking = ANTHROPIC_VENDOR.call(request("hi"));

        assertThat(exchanges(blocking.raw())).hasSize(1);
        assertThat(exchanges(blocking.raw()).get(0).get("status")).isEqualTo(200);
        assertThat(ANTHROPIC.requests()).hasSize(1);
    }

    @Test
    void openAiBlockingAndStreamingRequestsAreCapturedAndNeverCarryTheHeader() {
        OPENAI.respondWith(r -> r.body().contains("\"stream\":true") ? Reply.sse(OPENAI_STREAM)
                : Reply.json(openAiReply("chatcmpl-1")));

        var blocking = OPENAI_VENDOR.call(request("hi"));
        var streamed = OPENAI_VENDOR.stream(request("hi"), delta -> {
        });

        assertThat(exchanges(blocking.raw()).get(0).get("status")).isEqualTo(200);
        assertThat(exchanges(streamed.raw())).hasSize(1);
        assertThat(exchanges(streamed.raw()).get(0).get("body")).isEqualTo(OPENAI_STREAM);
        assertThat(OPENAI.requests()).hasSize(2);
    }

    @Test
    void theEmbeddingClientCapturesItsRequest() {
        OPENAI.respondWith(r -> Reply.json("{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,"
                + "\"embedding\":[0.5,0.25]}],\"model\":\"m\",\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}"));

        var response = EMBEDDING_VENDOR.embed("text-embedding-3-small", null, List.of("x"),
                EmbeddingGateway.Purpose.QUERY);

        assertThat(exchanges(response.raw())).hasSize(1);
        assertThat(response.raw().get(LlmCallEntry.VENDOR_REQUESTS).toString()).contains("input");
    }

    // ----- nothing stays registered

    @Test
    void anErrorLeavesNoRegisteredExchangeAndCarriesTheVendorsAnswer() {
        OPENAI.respondWith(r -> Reply.status(400, "{\"error\":{\"message\":\"bad\"}}"));

        assertThatThrownBy(() -> OPENAI_VENDOR.call(request("hi"))).isInstanceOfSatisfying(VendorFailure.class,
                failure -> assertThat(exchanges(failure.raw()).get(0).get("status")).isEqualTo(400));
    }

    @Test
    void anAbandonedStreamLeavesNoRegisteredExchange() {
        OPENAI.respondWith(r -> Reply.sse(OPENAI_STREAM));

        assertThatThrownBy(() -> OPENAI_VENDOR.stream(request("hi"), delta -> {
            throw new IllegalStateException("the consumer went away");
        })).isInstanceOf(RuntimeException.class);
    }

    // ----- limits on a stream

    @Test
    void aStreamAboveTheLimitIsKeptCutAndMarkedWhileTheCallStillSucceeds() {
        RawExchange.configure(200);
        OPENAI.respondWith(r -> Reply.sse(OPENAI_STREAM));
        StringBuilder text = new StringBuilder();

        var response = OPENAI_VENDOR.stream(request("hi"), text::append);

        assertThat(text.toString()).isEqualTo("pong");
        Map<String, Object> exchange = exchanges(response.raw()).get(0);
        assertThat(exchange.get("truncated")).isEqualTo(true);
        assertThat(exchange.get("originalBytes")).isEqualTo((long) OPENAI_STREAM.length());
        assertThat(exchange.get("storedBytes")).isEqualTo(200);
        assertThat(OPENAI_STREAM).startsWith((String) exchange.get("body"));
    }

    // ----- concurrent calls do not see each other

    @Test
    void concurrentCallsKeepTheirOwnExchanges() throws Exception {
        Pattern number = Pattern.compile("go (\\d+)");
        OPENAI.respondWith(r -> {
            Matcher m = number.matcher(r.body());
            return Reply.json(openAiReply(m.find() ? "chatcmpl-" + m.group(1) : "chatcmpl-none"));
        });
        ANTHROPIC.respondWith(r -> {
            Matcher m = number.matcher(r.body());
            return Reply.json(ANTHROPIC_REPLY.replace("msg_ID", m.find() ? "msg_" + m.group(1) : "msg_none"));
        });
        int calls = 24;
        try (ExecutorService pool = Executors.newFixedThreadPool(12)) {
            List<Future<String>> results = new ArrayList<>();
            IntStream.range(0, calls).forEach(i -> results.add(pool.submit(() -> {
                boolean anthropic = i % 2 == 0;
                var response = anthropic ? ANTHROPIC_VENDOR.call(request("go " + i))
                        : OPENAI_VENDOR.call(request("go " + i));
                List<Map<String, Object>> ex = exchanges(response.raw());
                assertThat(ex).hasSize(1);
                String id = String.valueOf(((Map<?, ?>) ex.get(0).get("body")).get("id"));
                String sent = response.raw().get(LlmCallEntry.VENDOR_REQUESTS).toString();
                return id + "|" + sent.matches("(?s).*go " + i + "[^0-9].*");
            })));
            for (int i = 0; i < calls; i++) {
                String[] parts = results.get(i).get().split("\\|");
                assertThat(parts[0]).matches(".*[-_]" + i);
                assertThat(parts[1]).isEqualTo("true");
            }
        }
    }
}
