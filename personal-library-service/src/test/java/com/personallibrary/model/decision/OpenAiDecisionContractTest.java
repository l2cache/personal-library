package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.decision.MockVendorServer.Recorded;
import com.personallibrary.model.decision.MockVendorServer.Reply;

/**
 * The real {@code OpenAiDecisionModel} driven through our gateway against a local mock of {@code POST /v1/decisions}.
 * The decision file requests TypeSafe; the role switch (and the substitution when TypeSafe has no key) sends the same
 * file to OpenAI.
 */
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class OpenAiDecisionContractTest extends AbstractIntegrationTest {

    private static final MockVendorServer SERVER = new MockVendorServer();
    private static final java.nio.file.Path PROMPTS = temporaryPrompts();

    private static java.nio.file.Path temporaryPrompts() {
        try {
            return java.nio.file.Files.createTempDirectory("pl-openai-contract-prompts");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void vendors(DynamicPropertyRegistry registry) {
        registry.add("personal-library.vendors.openai.api-key", () -> "test-openai-key");
        registry.add("personal-library.vendors.openai.base-url", () -> SERVER.baseUrl() + "/v1");
        registry.add("personal-library.prompts.directory", () -> PROMPTS.toString());
        registry.add("personal-library.vendors.typesafe.api-key", () -> "");
        registry.add("personal-library.vendors.anthropic.api-key", () -> "");
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void reset() {
        SERVER.requests().clear();
        SERVER.respondWith(DecisionWire::openAiAnswers);
    }

    /** TypeSafe has no key here, so the substitution default sends the decision to openai/gpt-6-luna. */
    private DecisionOutcome decide(String purpose) {
        return gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", DecisionWire.MESSAGE),
                CallContext.of(purpose)));
    }

    private static final String GOLDEN_REQUEST = """
            {
              "model": "gpt-6-luna",
              "input": "I was charged twice for my subscription this month. Please refund the extra charge.",
              "questions": [
                {
                  "type": "predicate",
                  "name": "billing",
                  "instructions": "Is this message about billing?\\nAnswer \\"yes\\" if: The message is about a payment, an invoice or a refund.\\nAnswer \\"no\\" if: The message is about something else."
                },
                {
                  "type": "choice",
                  "name": "tone",
                  "instructions": "What is the tone of this message?",
                  "choices": [
                    { "value": "angry", "description": "An upset or hostile message" },
                    { "value": "calm", "description": "A neutral or polite message" },
                    { "value": "excited", "description": "An enthusiastic or eager message" }
                  ]
                },
                {
                  "type": "score",
                  "name": "urgency",
                  "instructions": "How urgent is this message?",
                  "levels": [
                    { "label": "can-wait", "description": "Nothing needs to happen soon" },
                    { "label": "this-week", "description": "Needs attention this week" },
                    { "label": "today", "description": "Needs attention today" }
                  ]
                }
              ]
            }
            """;

    @Test
    void theSameDecisionFileIsSentAsPredicateChoiceAndScoreToV1Decisions() {
        DecisionOutcome outcome = decide("contract.openai.golden");

        assertThat(SERVER.requests()).hasSize(1);
        Recorded request = SERVER.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/decisions");
        assertThat(request.header("Authorization")).isEqualTo("Bearer test-openai-key");
        assertThat(DecisionWire.body(request)).isEqualTo(DecisionWire.JSON.readTree(GOLDEN_REQUEST));
        assertThat(outcome.resolved().substituted()).isTrue();
        assertThat(outcome.resolved().vendor()).isEqualTo("openai");
    }

    @Test
    void requestBodyValidatesAgainstTheVendoredSchemaExcerpt() throws IOException {
        decide("contract.openai.schema");

        String schemaJson;
        try (InputStream in = getClass().getResourceAsStream("/contracts/openai-decisions-request.schema.json")) {
            assertThat(in).as("vendored schema excerpt").isNotNull();
            schemaJson = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schemaJson);

        assertThat(schema.validate(SERVER.requests().get(0).body(), InputFormat.JSON)).isEmpty();
        // The schema is not vacuous: a request without questions does not validate.
        assertThat(schema.validate("{\"model\":\"gpt-6-luna\",\"input\":\"x\"}", InputFormat.JSON)).isNotEmpty();
    }

    @Test
    void documentedResponseWithProbabilityArraysAndARefusalIsMapped() {
        SERVER.respondWith(r -> Reply.json("""
                {
                  "model": "gpt-6-luna",
                  "answers": [
                    { "type": "refusal", "name": "billing" },
                    { "type": "choice", "name": "tone", "choice": "calm", "confidence": 0.62,
                      "probabilities": [ { "value": "calm", "probability": 0.62 },
                                         { "value": "angry", "probability": 0.38 } ] },
                    { "type": "score", "name": "urgency", "score": 2, "confidence": 0.71,
                      "probabilities": [ { "value": 1, "label": "this-week", "probability": 0.29 },
                                         { "value": 2, "label": "today", "probability": 0.71 } ] }
                  ],
                  "usage": { "input_tokens": 88, "input_tokens_details": { "cached_tokens": 64,
                             "cache_write_tokens": 0 }, "output_tokens": 0,
                             "output_tokens_details": { "reasoning_tokens": 0 }, "total_tokens": 88 }
                }"""));

        DecisionOutcome outcome = decide("contract.openai.response");

        assertThat(outcome.model()).isEqualTo("gpt-6-luna");
        assertThat(outcome.yesNo("billing")).isInstanceOf(DecisionAnswer.Refused.class);
        assertThat(outcome.accepted("billing", null)).isFalse();
        var tone = (DecisionAnswer.Choice) outcome.choice("tone");
        assertThat(tone.option()).isEqualTo("calm");
        assertThat(tone.probabilities()).containsExactly(Map.entry("angry", 0.38), Map.entry("calm", 0.62),
                Map.entry("excited", 0.0));
        var urgency = (DecisionAnswer.Score) outcome.score("urgency");
        assertThat(urgency.value()).isEqualTo(2.0);
        assertThat(urgency.nearestLevel()).isEqualTo(2);
        assertThat(urgency.levelLabel()).isEqualTo("today");
        assertThat(urgency.probabilities()).as("a level the vendor omitted has probability 0")
                .containsExactly(0.0, 0.29, 0.71);
        assertThat(urgency.accepted()).isTrue();
    }

    @Test
    void usageAndCachedTokensAreLoggedAndRefusalIsRecordedInTheResult() {
        SERVER.respondWith(r -> Reply.json(DecisionWire.openAiAnswers(r).body().replace(
                "{\"type\":\"predicate\",\"name\":\"billing\",\"probability\":0.97}",
                "{\"type\":\"refusal\",\"name\":\"billing\"}")));

        DecisionOutcome outcome = decide("contract.openai.log");

        var row = jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", outcome.callId()).query().singleRow();
        assertThat(row).containsEntry("mode", "DECISION").containsEntry("vendor_requested", "typesafe")
                .containsEntry("model_requested", "jev-1.14.0").containsEntry("vendor", "openai")
                .containsEntry("model", "gpt-6-luna").containsEntry("input_tokens", 88)
                .containsEntry("output_tokens", 0).containsEntry("cache_read_tokens", 64)
                .containsEntry("status", "SUCCEEDED");
        assertThat(String.valueOf(row.get("result"))).contains("\"refused\": true");
        assertThat(String.valueOf(row.get("parameters"))).contains("substitution");
        assertThat(String.valueOf(row.get("request")) + row.get("parameters") + row.get("response"))
                .doesNotContain("test-openai-key");
    }

    @Test
    void thresholdByVendorUsesTheCalibrationOfTheAnsweringVendor() {
        // billing 0.97 passes accept-at 0.7 (default) and accept-at-by-vendor openai 0.75 alike; lower it.
        SERVER.respondWith(r -> Reply.json(DecisionWire.openAiAnswers(r).body().replace("0.97", "0.72")));

        DecisionOutcome outcome = decide("contract.openai.threshold");

        assertThat(outcome.yesNo("billing")).isEqualTo(new DecisionAnswer.YesNo(0.72, false));
    }

    @Test
    void rateLimitWithRetryHintIsRetriedByTheClient() {
        AtomicInteger count = new AtomicInteger();
        SERVER.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(429, "{\"error\":{\"message\":\"slow\"}}", Map.of("retry-after-ms", "20"))
                : DecisionWire.openAiAnswers(r));

        DecisionOutcome outcome = decide("contract.openai.429");

        assertThat(SERVER.requests()).hasSize(2);
        assertThat(outcome.callIds()).as("a retry is not a new call-log row").hasSize(1);
        assertThat(outcome.yesNo("billing").accepted()).isTrue();
    }

    @Test
    void serverErrorsAreRetriedAndGiveUpAsAnErrorRow() {
        SERVER.respondWith(r -> Reply.status(503, "{\"error\":{\"message\":\"down\"}}",
                Map.of("retry-after-ms", "5")));

        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionWire.MESSAGE), CallContext.of("contract.openai.503"))
                .withPriority(com.personallibrary.model.DecisionPriority.INTERACTIVE)))
                .isInstanceOf(ModelException.class);

        assertThat(SERVER.requests()).as("one attempt and two retries").hasSize(3);
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'contract.openai.503'")
                .query(String.class).single()).isEqualTo("ERROR");
    }

    @Test
    void rejectedKeyIsVendorAuthFailed() {
        SERVER.respondWith(r -> Reply.status(401, "{\"error\":{\"message\":\"Incorrect API key\"}}"));

        assertThatThrownBy(() -> decide("contract.openai.401")).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("VENDOR_AUTH_FAILED");
        var row = jdbc.sql("SELECT status, error FROM llm_call WHERE purpose = 'contract.openai.401'").query()
                .singleRow();
        assertThat(row).containsEntry("status", "ERROR");
        assertThat((String) row.get("error")).startsWith("VENDOR_AUTH_FAILED");
    }

    @Test
    void invalidRequestIsDecisionRequestInvalid() {
        SERVER.respondWith(r -> Reply.status(400, "{\"error\":{\"message\":\"Invalid value for questions[0].name\","
                + "\"type\":\"invalid_request_error\"}}"));

        assertThatThrownBy(() -> decide("contract.openai.400")).isInstanceOf(ModelException.class)
                .satisfies(e -> {
                    assertThat(((ModelException) e).code()).isEqualTo("DECISION_REQUEST_INVALID");
                    assertThat(e.getMessage()).contains("questions[0].name");
                });
    }

    @Test
    void moreThanFourHundredQuestionsAreSplitIntoRequestsOfAtMostFourHundred() throws IOException {
        String file = String.join("\n", "---", "version: 1", "role: classification", "vendor: openai",
                "model: gpt-6-luna", "variables: [items]", "questions:", "  q:", "    type: yes-no",
                "    for-each: items", "---", "## State", "fixed state", "", "## Question q",
                "Is {{item.name}} fine?", "");
        java.nio.file.Files.createDirectories(PROMPTS.resolve("test"));
        java.nio.file.Files.writeString(PROMPTS.resolve("test/many.md"), file);
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (int i = 0; i < 450; i++) {
            items.add(Map.of("key", "k" + i, "name", "item " + i));
        }

        DecisionOutcome outcome = gateway.decide(DecisionCall.of("test/many", Map.of("items", items),
                CallContext.of("contract.openai.many")));

        List<Integer> sizes = SERVER.requests().stream().map(r -> DecisionWire.body(r).get("questions").size())
                .toList();
        assertThat(sizes).containsExactly(400, 50);
        assertThat(outcome.answers()).hasSize(450);
        assertThat(outcome.acceptedItems("q")).hasSize(450);
        assertThat(outcome.callIds()).hasSize(2);
    }
}
