package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/**
 * Smoke tests against the real vendors with minimal prompts ({@code .\gradlew.bat liveTest}). A test skips itself
 * when its key variable is missing. The keys are read from the process environment, never printed.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class GenerationLiveTest extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    static {
        PROMPTS.write("schemas/capital.json", "{\"type\":\"object\",\"properties\":{\"capital\":{\"type\":\"string\"}},"
                + "\"required\":[\"capital\"],\"additionalProperties\":false}");
        PROMPTS.write("live/capital.md", "---\nversion: 1\nrole: generation\nvendor: anthropic\n"
                + "model: claude-haiku-5-5\neffort: low\nmax-tokens: 300\noutput-schema: schemas/capital.json\n"
                + "variables: [country]\n---\nName the capital of {{country}}.\n");
        PROMPTS.write("live/tool.md", "---\nversion: 1\nrole: generation\nvendor: anthropic\n"
                + "model: claude-haiku-5-5\neffort: low\nmax-tokens: 400\nvariables: []\n---\n"
                + "Call the tool named lookup once with key x, then reply with the tool result only.\n");
    }

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    GenerationGateway generation;
    @Autowired
    JdbcClient jdbc;

    private GenerationResult ping(String vendor, boolean stream, List<String> deltas) {
        PromptCall call = PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of("live.ping"))
                .withOverrides(new ModelOverride(vendor, null, null, null, null));
        return stream ? generation.stream(call, deltas::add) : generation.complete(call);
    }

    private Map<String, Object> row(GenerationResult r) {
        return jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", r.callId()).query().singleRow();
    }

    private void assertRealCall(GenerationResult r, String vendor) {
        assertThat(r.model().vendor()).isEqualTo(vendor);
        assertThat(r.model().substituted()).isFalse();
        assertThat(r.text().toLowerCase()).contains("pong");
        assertThat(r.usage().input()).isPositive();
        assertThat(r.usage().output()).isPositive();
        Map<String, Object> row = row(r);
        assertThat(row).containsEntry("vendor", vendor).containsEntry("status", "SUCCEEDED");
        assertVendorsOwnBodies(row, vendor);
        System.out.println("LIVE " + vendor + ": requested=" + r.model().modelRequested() + " answered="
                + r.answeringModel() + " tokens=" + r.usage() + " latencyMs=" + r.latencyMs() + " text='"
                + r.text().strip() + "'");
    }

    /** The stored exchange is the vendor's own: HTTP 200, its body shape, the request body as sent, no key material. */
    private void assertVendorsOwnBodies(Map<String, Object> row, String vendor) {
        tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var response = mapper.readTree(row.get("response").toString());
        var request = mapper.readTree(row.get("request").toString());
        var exchange = response.get("exchanges").get(0);
        assertThat(exchange.get("status").asInt()).isEqualTo(200);
        var body = exchange.get("body");
        if (exchange.path("stream").asBoolean(false)) {
            assertThat(body.asString()).contains("data:");
        } else if ("anthropic".equals(vendor)) {
            assertThat(body.get("type").asString()).isEqualTo("message");
            assertThat(body.get("id").asString()).startsWith("msg_");
        } else {
            assertThat(body.get("id").asString()).startsWith("chatcmpl-");
        }
        assertThat(request.get("vendorRequests").get(0).has("model")).isTrue();
        String stored = row.get("request") + " " + row.get("response") + " " + row.get("parameters");
        for (String name : List.of("PL_ANTHROPIC_API_KEY", "PL_OPENAI_API_KEY")) {
            String key = System.getenv(name);
            if (key != null && !key.isBlank()) {
                assertThat(stored).doesNotContain(key);
            }
        }
        assertThat(stored.toLowerCase()).doesNotContain("authorization").doesNotContain("x-api-key");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicComplete() {
        assertRealCall(ping("anthropic", false, null), "anthropic");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicStream() {
        List<String> deltas = new ArrayList<>();
        GenerationResult r = ping("anthropic", true, deltas);
        assertRealCall(r, "anthropic");
        assertThat(String.join("", deltas)).isEqualTo(r.text());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicStructuredOutput() {
        GenerationResult r = generation.complete(PromptCall.of("live/capital", Map.of("country", "France"),
                CallContext.of("live.structured")));

        assertThat(r.structuredJson()).contains("Paris");
        System.out.println("LIVE anthropic structured: " + r.structuredJson() + " tokens=" + r.usage());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicTemperatureIsNotSentToModelsThatRejectIt() {
        PromptCall call = PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of("live.temperature"))
                .withOverrides(new ModelOverride("anthropic", null, null, 0.2, null));

        GenerationResult r = generation.complete(call);

        assertThat(r.text().toLowerCase()).contains("pong");
        assertThat(row(r).get("parameters").toString()).contains("ignored").contains("temperature");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicToolCall() {
        List<String> seen = new ArrayList<>();
        GenerationTool tool = new GenerationTool("lookup", "Looks a value up by key",
                "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\"}},\"required\":[\"key\"]}",
                args -> {
                    seen.add(args);
                    return "VALUE-42";
                });

        GenerationResult r = generation.withTools(PromptCall.of("live/tool", Map.of(), CallContext.of("live.tool")),
                List.of(tool), 3);

        System.out.println("LIVE anthropic tool text='" + r.text() + "' seen=" + seen + " response=" + row(r).get("response"));
        assertThat(seen).isNotEmpty();
        assertThat(r.text()).contains("42");
        System.out.println("LIVE anthropic tool: args=" + seen + " tokens=" + r.usage() + " response="
                + row(r).get("response"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiComplete() {
        assertRealCall(ping("openai", false, null), "openai");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiStream() {
        List<String> deltas = new ArrayList<>();
        GenerationResult r = ping("openai", true, deltas);
        assertRealCall(r, "openai");
        assertThat(String.join("", deltas)).isEqualTo(r.text());
    }

    @Autowired
    EmbeddingGateway embeddings;

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiEmbeddings() {
        EmbeddingGateway.Result r = embeddings.embed(new EmbeddingGateway.Call("openai",
                "text-embedding-3-small", List.of("ping"), EmbeddingGateway.Purpose.QUERY,
                CallContext.of("live.embed")));

        assertThat(r.model().vendor()).isEqualTo("openai");
        assertThat(r.vectors()).hasSize(1);
        assertThat(r.dimensions()).isEqualTo(1536);
        var stored = jdbc.sql("SELECT response::text FROM llm_call WHERE id = :id").param("id", r.callId())
                .query(String.class).single();
        assertThat(stored).contains("\"object\": \"list\"").contains("\"status\": 200");
        assertThat(r.usage().input()).isPositive();
        System.out.println("LIVE openai embeddings: dims=" + r.dimensions() + " tokens=" + r.usage());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiStructuredOutput() {
        GenerationResult r = generation.complete(PromptCall.of("live/capital", Map.of("country", "France"),
                CallContext.of("live.structured")).withOverrides(new ModelOverride("openai", null, null, null, null)));

        assertThat(r.structuredJson()).contains("Paris");
        System.out.println("LIVE openai structured: " + r.structuredJson() + " tokens=" + r.usage());
    }
}
