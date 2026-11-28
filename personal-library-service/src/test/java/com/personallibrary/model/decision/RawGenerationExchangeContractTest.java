package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.MediaAttachment;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.decision.MockVendorServer.Reply;

import tools.jackson.databind.JsonNode;

/**
 * What the call log stores for generation and embeddings: the request body as sent and, per vendor request, the
 * vendor's HTTP status and body as received (SSE text for streams), for Anthropic and OpenAI against local mocks.
 */
class RawGenerationExchangeContractTest extends AbstractDecisionContractTest {

    @Autowired
    GenerationGateway generation;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void reset() {
        ANTHROPIC.requests().clear();
        OPENAI.requests().clear();
    }

    /** The capture header ties a request to its exchange inside the application; no vendor may ever receive it. */
    @AfterEach
    void noRequestCarriesTheCaptureHeader() {
        for (var mock : List.of(ANTHROPIC, OPENAI)) {
            for (var request : mock.requests()) {
                assertThat(request.headers().keySet()).as("headers of %s", request.path())
                        .noneMatch(name -> name.equalsIgnoreCase("X-PL-Capture"));
            }
        }
    }

    // ----- vendor replies

    private static final String ANTHROPIC_TEXT = """
            {"id":"msg_01","type":"message","role":"assistant","model":"claude-haiku-5-5",
             "content":[{"type":"text","text":"pong"}],"stop_reason":"end_turn","stop_sequence":null,
             "usage":{"input_tokens":21,"output_tokens":4}}""";

    private static final String ANTHROPIC_TOOL = """
            {"id":"msg_02","type":"message","role":"assistant","model":"claude-haiku-5-5",
             "content":[{"type":"tool_use","id":"toolu_01","name":"search","input":{"q":"x"}}],
             "stop_reason":"tool_use","stop_sequence":null,"usage":{"input_tokens":30,"output_tokens":9}}""";

    private static final String ANTHROPIC_STREAM = String.join("\n",
            "event: message_start",
            "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_03\",\"type\":\"message\","
                    + "\"role\":\"assistant\",\"model\":\"claude-haiku-5-5\",\"content\":[],\"stop_reason\":null,"
                    + "\"stop_sequence\":null,\"usage\":{\"input_tokens\":21,\"output_tokens\":1}}}", "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\","
                    + "\"text\":\"\"}}", "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\","
                    + "\"text\":\"po\"}}", "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\","
                    + "\"text\":\"ng\"}}", "",
            "event: content_block_stop", "data: {\"type\":\"content_block_stop\",\"index\":0}", "",
            "event: message_delta",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\",\"stop_sequence\":null},"
                    + "\"usage\":{\"output_tokens\":4}}", "",
            "event: message_stop", "data: {\"type\":\"message_stop\"}", "", "");

    private static final String OPENAI_TEXT = """
            {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"gpt-5.5",
             "choices":[{"index":0,"message":{"role":"assistant","content":"pong"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":21,"completion_tokens":4,"total_tokens":25}}""";

    private static final String OPENAI_TOOL = """
            {"id":"chatcmpl-2","object":"chat.completion","created":1,"model":"gpt-5.5",
             "choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[
               {"id":"call_1","type":"function","function":{"name":"search","arguments":"{\\"q\\":\\"x\\"}"}}]},
               "finish_reason":"tool_calls"}],
             "usage":{"prompt_tokens":30,"completion_tokens":9,"total_tokens":39}}""";

    private static String openAiChunk(String delta, String finish, String usage) {
        return "data: {\"id\":\"chatcmpl-3\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                + "\"model\":\"gpt-5.5\",\"choices\":[" + (delta == null ? "" : "{\"index\":0,\"delta\":" + delta
                + ",\"finish_reason\":" + finish + "}") + "]" + (usage == null ? "" : ",\"usage\":" + usage) + "}\n\n";
    }

    private static final String OPENAI_STREAM = openAiChunk("{\"role\":\"assistant\",\"content\":\"po\"}", "null", null)
            + openAiChunk("{\"content\":\"ng\"}", "null", null)
            + openAiChunk("{}", "\"stop\"", null)
            + openAiChunk(null, null, "{\"prompt_tokens\":21,\"completion_tokens\":4,\"total_tokens\":25}")
            + "data: [DONE]\n\n";

    // ----- helpers

    private PromptCall anthropic(String purpose) {
        return PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of(purpose));
    }

    private PromptCall openai(String purpose) {
        return anthropic(purpose).withOverrides(ModelOverride.model("openai", "gpt-5.5"));
    }

    private JsonNode json(String text) {
        return DecisionWire.JSON.readTree(text);
    }

    private JsonNode column(String purpose, String column) {
        return json(jdbc.sql("SELECT " + column + "::text FROM llm_call WHERE purpose = :p ORDER BY started_at, id")
                .param("p", purpose).query(String.class).list().get(0));
    }

    private void assertNoSecrets(String purpose) {
        String all = jdbc.sql("SELECT concat(request::text, parameters::text, response::text, coalesce(error, '')) "
                + "FROM llm_call WHERE purpose = :p").param("p", purpose).query(String.class).list().toString();
        assertThat(all).doesNotContain("test-anthropic-key").doesNotContain("test-openai-key")
                .doesNotContainIgnoringCase("authorization").doesNotContain("Bearer")
                .doesNotContain("x-api-key").doesNotContain("X-PL-Capture");
    }

    private static GenerationTool searchTool() {
        return new GenerationTool("search", "search", "{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}}}",
                args -> "found it");
    }

    // ----- success

    @Test
    void anthropicStoresTheRequestAsSentAndTheResponseAsServed() {
        ANTHROPIC.respondWith(r -> Reply.json(ANTHROPIC_TEXT));

        GenerationResult result = generation.complete(anthropic("rawgen.anthropic.ok"));

        assertThat(result.text()).isEqualTo("pong");
        JsonNode response = column("rawgen.anthropic.ok", "response");
        assertThat(response.get("exchanges")).hasSize(1);
        JsonNode exchange = response.get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        assertThat(exchange.get("attemptCount").asInt()).isEqualTo(1);
        assertThat(exchange.get("body")).isEqualTo(json(ANTHROPIC_TEXT));
        assertThat(response.get("mapped").get("finishReason")).isNotNull();
        JsonNode request = column("rawgen.anthropic.ok", "request");
        assertThat(request.get("vendorRequests")).hasSize(1);
        assertThat(request.get("vendorRequests").get(0)).isEqualTo(json(ANTHROPIC.requests().get(0).body()));
        assertThat(request.get("vendorRequests").get(0).get("model").asString()).isEqualTo("claude-haiku-5-5");
        assertThat(request.has("user")).as("the logical request stays").isTrue();
        assertNoSecrets("rawgen.anthropic.ok");
    }

    @Test
    void openAiStoresTheRequestAsSentAndTheResponseAsServed() {
        OPENAI.respondWith(r -> Reply.json(OPENAI_TEXT));

        generation.complete(openai("rawgen.openai.ok"));

        JsonNode exchange = column("rawgen.openai.ok", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        assertThat(exchange.get("body")).isEqualTo(json(OPENAI_TEXT));
        JsonNode request = column("rawgen.openai.ok", "request");
        assertThat(request.get("vendorRequests").get(0)).isEqualTo(json(OPENAI.requests().get(0).body()));
        assertNoSecrets("rawgen.openai.ok");
    }

    // ----- errors and retries

    @Test
    void anthropicErrorResponseIsStoredOnTheErrorRow() {
        String body = "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"max_tokens\"}}";
        ANTHROPIC.respondWith(r -> Reply.status(400, body));

        assertThatThrownBy(() -> generation.complete(anthropic("rawgen.anthropic.400")))
                .isInstanceOf(ModelException.class);

        JsonNode exchange = column("rawgen.anthropic.400", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(400);
        assertThat(exchange.get("body")).isEqualTo(json(body));
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'rawgen.anthropic.400'")
                .query(String.class).single()).isEqualTo("ERROR");
        assertThat(column("rawgen.anthropic.400", "request").get("vendorRequests")).hasSize(1);
        assertNoSecrets("rawgen.anthropic.400");
    }

    @Test
    void openAiErrorResponseIsStoredOnTheErrorRow() {
        String body = "{\"error\":{\"message\":\"Invalid value\",\"type\":\"invalid_request_error\"}}";
        OPENAI.respondWith(r -> Reply.status(400, body));

        assertThatThrownBy(() -> generation.complete(openai("rawgen.openai.400"))).isInstanceOf(ModelException.class);

        JsonNode exchange = column("rawgen.openai.400", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(400);
        assertThat(exchange.get("body")).isEqualTo(json(body));
    }

    @Test
    void anthropicRetried429ThenOkKeepsBothAttempts() {
        AtomicInteger count = new AtomicInteger();
        String limited = "{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"slow\"}}";
        ANTHROPIC.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(429, limited, DecisionWire.retryAfterMs(20)) : Reply.json(ANTHROPIC_TEXT));

        generation.complete(anthropic("rawgen.anthropic.429"));

        JsonNode exchange = column("rawgen.anthropic.429", "response").get("exchanges").get(0);
        assertThat(exchange.get("attemptCount").asInt()).isEqualTo(2);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        assertThat(exchange.get("body")).isEqualTo(json(ANTHROPIC_TEXT));
        assertThat(exchange.get("retried").get(0).get("status").asInt()).isEqualTo(429);
        assertThat(exchange.get("retried").get(0).get("body")).isEqualTo(json(limited));
        assertThat(column("rawgen.anthropic.429", "request").get("vendorRequests")).as("one vendor request").hasSize(1);
    }

    @Test
    void openAiRetried429ThenOkKeepsBothAttempts() {
        AtomicInteger count = new AtomicInteger();
        String limited = "{\"error\":{\"message\":\"slow down\"}}";
        OPENAI.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(429, limited, DecisionWire.retryAfterMs(20)) : Reply.json(OPENAI_TEXT));

        generation.complete(openai("rawgen.openai.429"));

        JsonNode exchange = column("rawgen.openai.429", "response").get("exchanges").get(0);
        assertThat(exchange.get("attemptCount").asInt()).isEqualTo(2);
        assertThat(exchange.get("body")).isEqualTo(json(OPENAI_TEXT));
        assertThat(exchange.get("retried").get(0).get("body")).isEqualTo(json(limited));
    }

    // ----- streaming

    @Test
    void anthropicStoresTheRawEventStream() {
        ANTHROPIC.respondWith(r -> Reply.sse(ANTHROPIC_STREAM));
        StringBuilder delivered = new StringBuilder();

        generation.stream(anthropic("rawgen.anthropic.stream"), delivered::append);

        assertThat(delivered.toString()).isEqualTo("pong");
        JsonNode exchange = column("rawgen.anthropic.stream", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        assertThat(exchange.get("stream").asBoolean()).isTrue();
        assertThat(exchange.get("body").asString()).isEqualTo(ANTHROPIC_STREAM);
        assertNoSecrets("rawgen.anthropic.stream");
    }

    @Test
    void openAiStoresTheRawEventStream() {
        OPENAI.respondWith(r -> Reply.sse(OPENAI_STREAM));
        StringBuilder delivered = new StringBuilder();

        generation.stream(openai("rawgen.openai.stream"), delivered::append);

        assertThat(delivered.toString()).isEqualTo("pong");
        JsonNode exchange = column("rawgen.openai.stream", "response").get("exchanges").get(0);
        assertThat(exchange.get("body").asString()).isEqualTo(OPENAI_STREAM);
        assertThat(column("rawgen.openai.stream", "request").get("vendorRequests").get(0).get("stream").asBoolean())
                .isTrue();
    }

    @Test
    void aStreamCutShortIsStoredAsFarAsItWasReceived() {
        String cut = OPENAI_STREAM.substring(0, OPENAI_STREAM.indexOf("\"ng\""));
        OPENAI.respondWith(r -> Reply.sse(cut).cutShort());
        StringBuilder delivered = new StringBuilder();

        assertThatThrownBy(() -> generation.stream(openai("rawgen.openai.cut"), delivered::append))
                .isInstanceOf(RuntimeException.class);

        JsonNode exchange = column("rawgen.openai.cut", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        assertThat(cut).startsWith(exchange.get("body").asString());
        assertThat(exchange.get("body").asString()).contains("\"po\"");
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'rawgen.openai.cut'").query(String.class)
                .single()).isEqualTo("ERROR");
    }

    // ----- tool loop

    @Test
    void anthropicToolLoopStoresBothVendorRequestsAndResponses() {
        AtomicInteger count = new AtomicInteger();
        ANTHROPIC.respondWith(r -> count.getAndIncrement() == 0 ? Reply.json(ANTHROPIC_TOOL)
                : Reply.json(ANTHROPIC_TEXT));

        GenerationResult result = generation.withTools(anthropic("rawgen.anthropic.tools"), List.of(searchTool()), 3);

        assertThat(result.text()).isEqualTo("pong");
        JsonNode response = column("rawgen.anthropic.tools", "response");
        assertThat(response.get("exchanges")).hasSize(2);
        assertThat(response.get("exchanges").get(0).get("body")).isEqualTo(json(ANTHROPIC_TOOL));
        assertThat(response.get("exchanges").get(1).get("body")).isEqualTo(json(ANTHROPIC_TEXT));
        JsonNode requests = column("rawgen.anthropic.tools", "request").get("vendorRequests");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0)).isEqualTo(json(ANTHROPIC.requests().get(0).body()));
        assertThat(requests.get(1)).isEqualTo(json(ANTHROPIC.requests().get(1).body()));
        assertThat(requests.get(1).toString()).contains("found it").contains("toolu_01");
        assertThat(response.get("mapped").get("toolInvocations")).hasSize(1);
        assertThat(response.get("mapped").get("requests").asInt()).isEqualTo(2);
    }

    @Test
    void openAiToolLoopStoresBothVendorRequestsAndResponses() {
        AtomicInteger count = new AtomicInteger();
        OPENAI.respondWith(r -> count.getAndIncrement() == 0 ? Reply.json(OPENAI_TOOL) : Reply.json(OPENAI_TEXT));

        generation.withTools(openai("rawgen.openai.tools"), List.of(searchTool()), 3);

        JsonNode response = column("rawgen.openai.tools", "response");
        assertThat(response.get("exchanges")).hasSize(2);
        assertThat(response.get("exchanges").get(0).get("body")).isEqualTo(json(OPENAI_TOOL));
        assertThat(response.get("exchanges").get(1).get("body")).isEqualTo(json(OPENAI_TEXT));
        JsonNode requests = column("rawgen.openai.tools", "request").get("vendorRequests");
        assertThat(requests.get(1)).isEqualTo(json(OPENAI.requests().get(1).body()));
        assertThat(requests.get(1).toString()).contains("found it").contains("call_1");
    }

    // ----- attachments

    private static final byte[] IMAGE = IntStream.range(0, 4096).mapToObj(i -> (byte) (i * 31)).collect(
            Collectors.collectingAndThen(Collectors.toList(), list -> {
                byte[] bytes = new byte[list.size()];
                for (int i = 0; i < bytes.length; i++) {
                    bytes[i] = list.get(i);
                }
                return bytes;
            }));

    private void assertImageNotStored(String purpose, MediaAttachment attachment) {
        String stored = column(purpose, "request").toString() + column(purpose, "response");
        String base64 = Base64.getEncoder().encodeToString(IMAGE);
        assertThat(stored).doesNotContain(base64.substring(0, 200)).doesNotContain(";base64,");
        JsonNode requests = column(purpose, "request").get("vendorRequests");
        String sent = requests.toString();
        assertThat(sent).contains("\"redacted\":\"media\"").contains(attachment.sha256())
                .contains("book:42/COVER").contains("\"bytes\":" + IMAGE.length).contains("image/png");
    }

    @Test
    void anAnthropicImageIsStoredAsItsDescriptorNotAsBase64() {
        ANTHROPIC.respondWith(r -> Reply.json(ANTHROPIC_TEXT));
        MediaAttachment image = new MediaAttachment("image/png", IMAGE, "book:42/COVER");

        generation.complete(anthropic("rawgen.anthropic.image").withAttachments(List.of(image)));

        assertThat(ANTHROPIC.requests().get(0).body()).as("the vendor did get the bytes")
                .contains(Base64.getEncoder().encodeToString(IMAGE).substring(0, 200));
        assertImageNotStored("rawgen.anthropic.image", image);
    }

    @Test
    void anOpenAiImageIsStoredAsItsDescriptorNotAsBase64() {
        OPENAI.respondWith(r -> Reply.json(OPENAI_TEXT));
        MediaAttachment image = new MediaAttachment("image/png", IMAGE, "book:42/COVER");

        generation.complete(openai("rawgen.openai.image").withAttachments(List.of(image)));

        assertThat(OPENAI.requests().get(0).body()).contains(";base64,");
        assertImageNotStored("rawgen.openai.image", image);
    }

    @Test
    void twoAttachmentsAreStoredAsTwoDescriptorsWithTheirOwnSource() {
        ANTHROPIC.respondWith(r -> Reply.json(ANTHROPIC_TEXT));
        byte[] back = java.util.Arrays.copyOf(IMAGE, 1500);
        MediaAttachment cover = new MediaAttachment("image/png", IMAGE, "book:42/COVER");
        MediaAttachment last = new MediaAttachment("image/png", back, "book:42/BACK");

        generation.complete(anthropic("rawgen.anthropic.two").withAttachments(List.of(cover, last)));

        String sent = column("rawgen.anthropic.two", "request").get("vendorRequests").toString();
        assertThat(sent).contains("book:42/COVER").contains("book:42/BACK").contains(cover.sha256())
                .contains(last.sha256()).doesNotContain(Base64.getEncoder().encodeToString(IMAGE).substring(0, 100));
    }

    @Test
    void aNulCharacterInTheVendorsAnswerDoesNotLoseTheRow() {
        ANTHROPIC.respondWith(r -> Reply.json(ANTHROPIC_TEXT.replace("pong", "po\\u0000ng")));

        GenerationResult result = generation.complete(anthropic("rawgen.anthropic.nul"));

        assertThat(result.text()).contains("po").contains("ng");
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = 'rawgen.anthropic.nul'")
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("SELECT response_text FROM llm_call WHERE purpose = 'rawgen.anthropic.nul'")
                .query(String.class).single()).doesNotContain("\0").contains("\\u0000");
    }

    // ----- embeddings

    private static String embeddingReply(int count, int dims) {
        String vector = IntStream.range(0, dims).mapToObj(i -> "0.01").collect(Collectors.joining(","));
        String data = IntStream.range(0, count).mapToObj(i -> "{\"object\":\"embedding\",\"index\":" + i
                + ",\"embedding\":[" + vector + "]}").collect(Collectors.joining(","));
        return "{\"object\":\"list\",\"data\":[" + data + "],\"model\":\"text-embedding-3-small\","
                + "\"usage\":{\"prompt_tokens\":6,\"total_tokens\":6}}";
    }

    @Test
    void embeddingInputsWithoutAReferenceStayVerbatimAndVectorsAreReducedToTheirHash() {
        String reply = embeddingReply(2, 1536);
        OPENAI.respondWith(r -> Reply.json(reply));

        var result = embeddings.embed(EmbeddingGateway.Call.of(List.of("alpha", "beta"),
                EmbeddingGateway.Purpose.QUERY, CallContext.of("rawgen.embed.ok")));

        assertThat(result.vectors()).hasSize(2);
        JsonNode exchange = column("rawgen.embed.ok", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        JsonNode served = json(reply);
        JsonNode body = exchange.get("body");
        assertThat(body.get("model")).isEqualTo(served.get("model"));
        assertThat(body.get("usage")).isEqualTo(served.get("usage"));
        assertThat(body.get("data")).hasSize(2);
        JsonNode first = body.get("data").get(0);
        assertThat(first.get("index").asInt()).isEqualTo(0);
        assertThat(first.get("embedding").get("dimensions").asInt()).isEqualTo(1536);
        assertThat(first.get("embedding").get("sha256").asString()).hasSize(64);
        assertThat(exchange.toString()).as("no vector numbers are stored").doesNotContain("0.01");
        JsonNode sent = column("rawgen.embed.ok", "request").get("vendorRequests").get(0);
        assertThat(sent.get("input")).isEqualTo(json("[\"alpha\",\"beta\"]"));
        assertThat(sent.get("model")).isEqualTo(json(OPENAI.requests().get(0).body()).get("model"));
        assertThat(column("rawgen.embed.ok", "request").get("inputs")).isEqualTo(json("[\"alpha\",\"beta\"]"));
        assertNoSecrets("rawgen.embed.ok");
    }

    @Test
    void embeddingInputsWithAReferenceAreStoredAsDescriptorsInTheRequestAndTheVendorRequest() {
        OPENAI.respondWith(r -> Reply.json(embeddingReply(2, 8)));
        String chunk = "A long chunk of a book that must not be copied into the call log. ".repeat(20);

        embeddings.embed(EmbeddingGateway.Call.of(List.of(chunk, "ad-hoc question"),
                EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("rawgen.embed.refs"))
                .withReferences(java.util.Arrays.asList("chunk:7", null)));

        assertThat(OPENAI.requests().get(0).body()).as("the vendor did get the text").contains("A long chunk");
        JsonNode request = column("rawgen.embed.refs", "request");
        for (JsonNode inputs : List.of(request.get("inputs"), request.get("vendorRequests").get(0).get("input"))) {
            assertThat(inputs.get(0).get("chars").asInt()).isEqualTo(chunk.length());
            assertThat(inputs.get(0).get("ref").asString()).isEqualTo("chunk:7");
            assertThat(inputs.get(0).get("sha256").asString()).hasSize(64);
            assertThat(inputs.get(1).asString()).isEqualTo("ad-hoc question");
        }
        assertThat(request.toString()).doesNotContain("A long chunk");
    }

    @Test
    void openAiEmbeddingErrorIsStored() {
        String body = "{\"error\":{\"message\":\"bad input\",\"type\":\"invalid_request_error\"}}";
        OPENAI.respondWith(r -> Reply.status(400, body));

        assertThatThrownBy(() -> embeddings.embed(EmbeddingGateway.Call.of(List.of("alpha"),
                EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("rawgen.embed.400"))))
                .isInstanceOf(ModelException.class);

        JsonNode exchange = column("rawgen.embed.400", "response").get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(400);
        assertThat(exchange.get("body")).isEqualTo(json(body));
    }
}
