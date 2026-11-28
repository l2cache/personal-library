package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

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
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.decision.MockVendorServer.Recorded;
import com.personallibrary.model.decision.MockVendorServer.Reply;

import tools.jackson.databind.JsonNode;

/**
 * The real {@code SystemOneDecisionModel} driven through our gateway against a local mock of {@code POST /v1/systemone}:
 * the request body for {@code system/ping-decision}, the documented response shapes, and the error handling.
 */
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class TypeSafeDecisionContractTest extends AbstractIntegrationTest {

    private static final MockVendorServer SERVER = new MockVendorServer();

    @DynamicPropertySource
    static void vendors(DynamicPropertyRegistry registry) {
        registry.add("personal-library.vendors.typesafe.api-key", () -> "test-typesafe-key");
        registry.add("personal-library.vendors.typesafe.base-url", SERVER::baseUrl);
        registry.add("personal-library.vendors.openai.api-key", () -> "");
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
        SERVER.respondWith(DecisionWire::typeSafeAnswers);
    }

    private DecisionOutcome decide(String purpose) {
        return gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", DecisionWire.MESSAGE),
                CallContext.of(purpose)));
    }

    private static final String GOLDEN_REQUEST = """
            {
              "model": "jev-1.14.0",
              "state": "I was charged twice for my subscription this month. Please refund the extra charge.",
              "questions": {
                "billing": {
                  "type": "noul",
                  "instructions": "Is this message about billing?",
                  "criteria": {
                    "true": "The message is about a payment, an invoice or a refund.",
                    "false": "The message is about something else."
                  }
                },
                "tone": {
                  "type": "choice",
                  "instructions": "What is the tone of this message?",
                  "criteria": {
                    "angry": "An upset or hostile message",
                    "calm": "A neutral or polite message",
                    "excited": "An enthusiastic or eager message"
                  }
                },
                "urgency": {
                  "type": "score",
                  "instructions": "How urgent is this message?",
                  "criteria": [
                    { "label": "can-wait", "description": "Nothing needs to happen soon" },
                    { "label": "this-week", "description": "Needs attention this week" },
                    { "label": "today", "description": "Needs attention today" }
                  ]
                }
              }
            }
            """;

    @Test
    void requestBodyForThePingDecisionEqualsTheGoldenJson() {
        decide("contract.typesafe.golden");

        assertThat(SERVER.requests()).hasSize(1);
        Recorded request = SERVER.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/systemone");
        assertThat(request.header("Authorization")).isEqualTo("Bearer test-typesafe-key");
        assertThat(DecisionWire.body(request)).isEqualTo(DecisionWire.JSON.readTree(GOLDEN_REQUEST));
    }

    @Test
    void requestBodyValidatesAgainstTheVendoredOpenApiSnapshot() throws IOException {
        decide("contract.typesafe.schema");

        JsonNode openApi;
        try (InputStream in = getClass().getResourceAsStream("/contracts/typesafe-openapi.json")) {
            assertThat(in).as("vendored OpenAPI snapshot").isNotNull();
            openApi = DecisionWire.JSON.readTree(in);
        }
        // The request schema refers to #/components/schemas/..., so it is validated as a part of the whole document.
        var root = DecisionWire.JSON.createObjectNode();
        root.setAll((tools.jackson.databind.node.ObjectNode) openApi.get("components").get("schemas")
                .get("SystemOneRequest"));
        root.set("components", openApi.get("components"));
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(root.toString());

        var errors = schema.validate(SERVER.requests().get(0).body(), InputFormat.JSON);

        assertThat(errors).extracting(e -> e.getMessage()).isEmpty();
        // The check is not vacuous: a request without state does not validate.
        assertThat(schema.validate("{\"model\":\"jev-1.14.0\",\"questions\":{}}", InputFormat.JSON)).isNotEmpty();
    }

    @Test
    void documentedResponseIsMappedToTypedAnswersWithTheVersionedModel() {
        SERVER.respondWith(r -> Reply.json("""
                {
                  "model": "jev-1.14.0",
                  "answers": {
                    "billing": { "type": "noul", "noul": 0.98 },
                    "tone": { "type": "choice", "choice": "calm", "confidence": 0.7,
                              "probabilities": { "angry": 0.15, "calm": 0.8, "excited": 0.05 } },
                    "urgency": { "type": "score", "score": 1.7, "confidence": 0.55,
                                 "legend": { "0": "Nothing needs to happen soon", "1": "Needs attention this week",
                                             "2": "Needs attention today" },
                                 "probabilities": { "0": 0.1, "1": 0.1, "2": 0.8 } }
                  },
                  "usage": { "input_tokens": 120, "output_tokens": 12 }
                }"""));

        DecisionOutcome outcome = decide("contract.typesafe.response");

        assertThat(outcome.model()).isEqualTo("jev-1.14.0");
        assertThat(outcome.resolved().vendor()).isEqualTo("typesafe");
        assertThat(outcome.resolved().substituted()).isFalse();
        assertThat(outcome.yesNo("billing")).isEqualTo(new DecisionAnswer.YesNo(0.98, true));
        var tone = (DecisionAnswer.Choice) outcome.choice("tone");
        assertThat(tone.option()).isEqualTo("calm");
        assertThat(tone.confidence()).isEqualTo(0.7);
        assertThat(tone.probabilities()).containsExactly(Map.entry("angry", 0.15), Map.entry("calm", 0.8),
                Map.entry("excited", 0.05));
        assertThat(tone.accepted()).isTrue();
        var urgency = (DecisionAnswer.Score) outcome.score("urgency");
        assertThat(urgency.value()).as("fractional score").isEqualTo(1.7);
        assertThat(urgency.nearestLevel()).isEqualTo(2);
        assertThat(urgency.levelLabel()).isEqualTo("today");
        assertThat(urgency.probabilities()).containsExactly(0.1, 0.1, 0.8);
        assertThat(urgency.confidence()).isEqualTo(0.55);
        assertThat(urgency.accepted()).as("confidence 0.55 >= 0.5 and level 2 >= min-level 1").isTrue();
        assertThat(outcome.usage().input()).isEqualTo(120);
        assertThat(outcome.usage().output()).isEqualTo(12);
    }

    @Test
    void theCallLogRecordsRequestedAndAnsweringModelAndTheTypedResult() {
        DecisionOutcome outcome = decide("contract.typesafe.log");

        var row = jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", outcome.callId()).query().singleRow();
        assertThat(row).containsEntry("mode", "DECISION").containsEntry("vendor_requested", "typesafe")
                .containsEntry("model_requested", "jev-1.14.0").containsEntry("vendor", "typesafe")
                .containsEntry("model", "jev-1.14.0").containsEntry("input_tokens", 120)
                .containsEntry("output_tokens", 12).containsEntry("status", "SUCCEEDED");
        assertThat(row.get("prompt_revision_id")).isNotNull();
        assertThat(row.get("prompt_version")).isEqualTo(1);
        assertThat(String.valueOf(row.get("result"))).contains("billing").contains("accepted");
        assertThat(String.valueOf(row.get("response"))).contains("jev-1.14.0");
        assertThat(String.valueOf(row.get("request")) + row.get("parameters") + row.get("response"))
                .doesNotContain("test-typesafe-key");
    }

    @Test
    void aModelAliasIsLoggedAsTheVersionThatAnswered() {
        SERVER.respondWith(r -> Reply.json(DecisionWire.typeSafeAnswers(r).body().replace("jev-1.14.0", "jev-1.15.0")));

        DecisionOutcome outcome = gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionWire.MESSAGE), CallContext.of("contract.typesafe.alias"))
                .withOverrides(com.personallibrary.model.ModelOverride.model("typesafe", "jev-latest")));

        assertThat(DecisionWire.body(SERVER.requests().get(0)).get("model").asString()).isEqualTo("jev-latest");
        var row = jdbc.sql("SELECT model_requested, model FROM llm_call WHERE id = :id").param("id", outcome.callId())
                .query().singleRow();
        assertThat(row).containsEntry("model_requested", "jev-latest").containsEntry("model", "jev-1.15.0");
        assertThat(outcome.model()).isEqualTo("jev-1.15.0");
    }

    @Test
    void rateLimitWithRetryHintIsRetried() {
        // The first hint uses TypeSafe's millisecond header, the second the standard Retry-After header.
        var queue = new java.util.concurrent.atomic.AtomicInteger();
        SERVER.respondWith(r -> switch (queue.getAndIncrement()) {
            case 0 -> Reply.status(429, "{\"detail\":\"slow down\"}", DecisionWire.retryAfterMs(20));
            case 1 -> Reply.status(429, "{\"detail\":\"slow down\"}", Map.of("Retry-After", "0"));
            default -> DecisionWire.typeSafeAnswers(r);
        });

        DecisionOutcome outcome = decide("contract.typesafe.429");

        assertThat(SERVER.requests()).hasSize(3);
        assertThat(outcome.yesNo("billing").accepted()).isTrue();
        assertThat(outcome.callIds()).as("a retry is not a new call-log row").hasSize(1);
    }

    @Test
    void overloadedStatus529IsRetried() {
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SERVER.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(529, "{\"detail\":\"overloaded\"}", DecisionWire.retryAfterMs(20))
                : DecisionWire.typeSafeAnswers(r));

        DecisionOutcome outcome = decide("contract.typesafe.529");

        assertThat(SERVER.requests()).hasSize(2);
        assertThat(outcome.model()).isEqualTo("jev-1.14.0");
    }

    @Test
    void interactiveCallsGiveUpAfterTwoRetries() {
        SERVER.respondWith(r -> Reply.status(529, "{\"detail\":\"overloaded\"}", DecisionWire.retryAfterMs(10)));

        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionWire.MESSAGE), CallContext.of("contract.typesafe.interactive"))
                .withPriority(DecisionPriority.INTERACTIVE))).isInstanceOf(ModelException.class);

        assertThat(SERVER.requests()).as("one attempt and two retries").hasSize(3);
        var row = jdbc.sql("SELECT status, error FROM llm_call WHERE purpose = 'contract.typesafe.interactive'")
                .query().singleRow();
        assertThat(row).containsEntry("status", "ERROR");
    }

    @Test
    void rejectedKeyIsVendorAuthFailedNotRetriedAndNeverSubstituted() {
        SERVER.respondWith(r -> Reply.status(401, "{\"detail\":\"invalid api key\"}"));

        assertThatThrownBy(() -> decide("contract.typesafe.401")).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("VENDOR_AUTH_FAILED");

        assertThat(SERVER.requests()).hasSize(1);
        var row = jdbc.sql("SELECT status, error, vendor FROM llm_call WHERE purpose = 'contract.typesafe.401'")
                .query().singleRow();
        assertThat(row).containsEntry("status", "ERROR").containsEntry("vendor", "typesafe");
        assertThat((String) row.get("error")).startsWith("VENDOR_AUTH_FAILED");
    }

    @Test
    void validationErrorIsDecisionRequestInvalidWithTheFieldPath() {
        SERVER.respondWith(r -> Reply.status(422, """
                {"detail":[{"loc":["body","questions","tone","criteria"],"msg":"Field required","type":"missing"}]}"""));

        assertThatThrownBy(() -> decide("contract.typesafe.422")).isInstanceOf(ModelException.class)
                .satisfies(e -> {
                    assertThat(((ModelException) e).code()).isEqualTo("DECISION_REQUEST_INVALID");
                    assertThat(e.getMessage()).contains("body.questions.tone.criteria").contains("Field required");
                });
        assertThat(SERVER.requests()).as("not retried").hasSize(1);
    }

    @Test
    void maxTokensExceededHalvesTheRequestAndEveryVendorRequestIsLogged() {
        SERVER.respondWith(r -> DecisionWire.body(r).get("questions").size() > 1
                ? Reply.status(400, "{\"detail\":{\"error\":\"max_tokens_exceeded\",\"message\":\"too many tokens\"}}")
                : DecisionWire.typeSafeAnswers(r));

        DecisionOutcome outcome = decide("contract.typesafe.split");

        // 3 questions: rejected, then halves of 1 and 2; the 2-question half is rejected too and halved again.
        List<Integer> sizes = SERVER.requests().stream().map(r -> DecisionWire.body(r).get("questions").size())
                .toList();
        assertThat(sizes).containsExactly(3, 1, 2, 1, 1);
        assertThat(outcome.answers()).containsOnlyKeys("billing", "tone", "urgency");
        var rows = jdbc.sql("SELECT status, parent_call_id, id, parameters ->> 'split' AS split FROM llm_call "
                + "WHERE purpose = 'contract.typesafe.split' ORDER BY started_at, id").query().listOfRows();
        assertThat(rows).extracting(r -> r.get("status")).containsExactly("ERROR", "SUCCEEDED", "ERROR", "SUCCEEDED",
                "SUCCEEDED");
        assertThat(rows.get(0).get("parent_call_id")).isNull();
        assertThat(rows.subList(1, 5)).extracting(r -> r.get("parent_call_id")).containsOnly(rows.get(0).get("id"));
        assertThat(outcome.callId()).isEqualTo(rows.get(0).get("id"));
    }

    @Test
    void aSingleQuestionRejectedAsTooLargeFailsWithDecisionTooLarge() {
        SERVER.respondWith(r -> Reply.status(400, "{\"detail\":\"max_tokens_exceeded\"}"));

        assertThatThrownBy(() -> decide("contract.typesafe.toolarge")).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_TOO_LARGE");

        // 3 -> 1 + 2, the single question already fails: the decision stops there.
        assertThat(SERVER.requests()).hasSize(2);
        var statuses = jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'contract.typesafe.toolarge'")
                .query(String.class).list();
        assertThat(statuses).containsOnly("ERROR");
    }
}
