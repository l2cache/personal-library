package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.decision.MockVendorServer.Reply;

import tools.jackson.databind.JsonNode;

/**
 * What the call log stores as {@code response}: the vendor's own HTTP status and body, per attempt, for successful and
 * failed requests of both vendors; and how a decision behaves when one question, one request or the vendor's answer
 * goes wrong.
 */
class DecisionRawResponseContractTest extends AbstractDecisionContractTest {

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void reset() {
        TYPESAFE.requests().clear();
        OPENAI.requests().clear();
        TYPESAFE.respondWith(DecisionWire::typeSafeAnswers);
        OPENAI.respondWith(DecisionWire::openAiAnswers);
    }

    private DecisionOutcome typesafe(String purpose) {
        return gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", DecisionWire.MESSAGE),
                CallContext.of(purpose)));
    }

    private DecisionOutcome openai(String purpose) {
        return gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", DecisionWire.MESSAGE),
                CallContext.of(purpose)).withOverrides(ModelOverride.model("openai", "gpt-6-luna")));
    }

    private JsonNode storedResponse(String purpose) {
        String json = jdbc.sql("SELECT response::text FROM llm_call WHERE purpose = :p ORDER BY started_at, id")
                .param("p", purpose).query(String.class).list().get(0);
        return DecisionWire.JSON.readTree(json);
    }

    private JsonNode servedBody(Reply reply) {
        return DecisionWire.JSON.readTree(reply.body());
    }

    private void assertNoSecrets(String purpose) {
        String all = jdbc.sql("SELECT concat(request::text, parameters::text, response::text, coalesce(error, '')) "
                + "FROM llm_call WHERE purpose = :p").param("p", purpose).query(String.class).list().toString();
        assertThat(all).doesNotContain("test-typesafe-key").doesNotContain("test-openai-key")
                .doesNotContainIgnoringCase("authorization").doesNotContain("Bearer");
    }

    @Test
    void typeSafeStoresItsResponseBodyAsServed() {
        Reply[] served = new Reply[1];
        TYPESAFE.respondWith(r -> served[0] = DecisionWire.typeSafeAnswers(r));

        typesafe("raw.typesafe.ok");

        JsonNode stored = storedResponse("raw.typesafe.ok");
        assertThat(stored.get("status").asInt()).isEqualTo(200);
        assertThat(stored.get("attemptCount").asInt()).isEqualTo(1);
        assertThat(stored.get("body")).isEqualTo(servedBody(served[0]));
        assertThat(stored.has("retried")).isFalse();
        assertNoSecrets("raw.typesafe.ok");
    }

    @Test
    void openAiStoresItsResponseBodyAsServed() {
        Reply[] served = new Reply[1];
        OPENAI.respondWith(r -> served[0] = DecisionWire.openAiAnswers(r));

        openai("raw.openai.ok");

        JsonNode stored = storedResponse("raw.openai.ok");
        assertThat(stored.get("status").asInt()).isEqualTo(200);
        assertThat(stored.get("body")).isEqualTo(servedBody(served[0]));
        assertNoSecrets("raw.openai.ok");
    }

    @Test
    void typeSafe422IsStoredWithItsBodyOnTheErrorRow() {
        String body = "{\"detail\":[{\"loc\":[\"body\",\"questions\",\"billing\"],\"msg\":\"bad question\","
                + "\"type\":\"value_error\"}]}";
        TYPESAFE.respondWith(r -> Reply.status(422, body));

        assertThatThrownBy(() -> typesafe("raw.typesafe.422")).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_REQUEST_INVALID");

        JsonNode stored = storedResponse("raw.typesafe.422");
        assertThat(stored.get("status").asInt()).isEqualTo(422);
        assertThat(stored.get("body")).isEqualTo(DecisionWire.JSON.readTree(body));
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'raw.typesafe.422'").query(String.class)
                .single()).isEqualTo("ERROR");
        assertNoSecrets("raw.typesafe.422");
    }

    @Test
    void openAi400IsStoredWithItsBodyOnTheErrorRow() {
        String body = "{\"error\":{\"message\":\"Invalid value for questions[0].name\","
                + "\"type\":\"invalid_request_error\"}}";
        OPENAI.respondWith(r -> Reply.status(400, body));

        assertThatThrownBy(() -> openai("raw.openai.400")).isInstanceOf(ModelException.class);

        JsonNode stored = storedResponse("raw.openai.400");
        assertThat(stored.get("status").asInt()).isEqualTo(400);
        assertThat(stored.get("body")).isEqualTo(DecisionWire.JSON.readTree(body));
    }

    @Test
    void typeSafeRetried429ThenOkKeepsBothResponsesAndTheAttemptCount() {
        AtomicInteger count = new AtomicInteger();
        String limited = "{\"detail\":\"rate limited\"}";
        Reply[] served = new Reply[1];
        TYPESAFE.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(429, limited, DecisionWire.retryAfterMs(20))
                : (served[0] = DecisionWire.typeSafeAnswers(r)));

        DecisionOutcome outcome = typesafe("raw.typesafe.429");

        assertThat(outcome.callIds()).hasSize(1);
        JsonNode stored = storedResponse("raw.typesafe.429");
        assertThat(stored.get("attemptCount").asInt()).isEqualTo(2);
        assertThat(stored.get("status").asInt()).isEqualTo(200);
        assertThat(stored.get("body")).isEqualTo(servedBody(served[0]));
        assertThat(stored.get("retried")).hasSize(1);
        assertThat(stored.get("retried").get(0).get("status").asInt()).isEqualTo(429);
        assertThat(stored.get("retried").get(0).get("body")).isEqualTo(DecisionWire.JSON.readTree(limited));
        assertNoSecrets("raw.typesafe.429");
    }

    @Test
    void openAiRetried429ThenOkKeepsBothResponses() {
        AtomicInteger count = new AtomicInteger();
        String limited = "{\"error\":{\"message\":\"slow down\"}}";
        Reply[] served = new Reply[1];
        OPENAI.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(429, limited, DecisionWire.retryAfterMs(20))
                : (served[0] = DecisionWire.openAiAnswers(r)));

        openai("raw.openai.429");

        JsonNode stored = storedResponse("raw.openai.429");
        assertThat(stored.get("attemptCount").asInt()).isEqualTo(2);
        assertThat(stored.get("body")).isEqualTo(servedBody(served[0]));
        assertThat(stored.get("retried").get(0).get("status").asInt()).isEqualTo(429);
        assertThat(stored.get("retried").get(0).get("body")).isEqualTo(DecisionWire.JSON.readTree(limited));
    }

    @Test
    void oneInvalidAnswerAmongManyKeepsTheValidOnesAndFailsOnlyThatQuestion() {
        TYPESAFE.respondWith(r -> {
            Reply ok = DecisionWire.typeSafeAnswers(r);
            return Reply.json(ok.body().replaceFirst("\"choice\":\"angry\"", "\"choice\":\"INVENTED\""));
        });

        DecisionOutcome outcome = typesafe("raw.typesafe.invalid-one");

        assertThat(outcome.answer("tone", null)).isInstanceOf(DecisionAnswer.Failed.class);
        assertThat(((DecisionAnswer.Failed) outcome.answer("tone", null)).code()).isEqualTo("MODEL_OUTPUT_INVALID");
        assertThat(outcome.yesNo("billing").accepted()).isTrue();
        assertThat(outcome.score("urgency").isUsable()).isTrue();
        assertThat(outcome.unusableAnswers()).containsOnlyKeys("tone");
        assertThat(outcome.complete()).isFalse();
        // The request was paid for and succeeded: the row is not an error, the failed question is marked in it.
        var row = jdbc.sql("SELECT status, result::text AS result FROM llm_call WHERE purpose = "
                + "'raw.typesafe.invalid-one'").query().singleRow();
        assertThat(row.get("status")).isEqualTo("SUCCEEDED");
        assertThat((String) row.get("result")).contains("\"failed\": true").contains("MODEL_OUTPUT_INVALID");
    }

    @Test
    void aMissingAnswerFailsThatQuestionOnly() {
        TYPESAFE.respondWith(r -> {
            Reply ok = DecisionWire.typeSafeAnswers(r);
            JsonNode root = DecisionWire.JSON.readTree(ok.body());
            ((tools.jackson.databind.node.ObjectNode) root.get("answers")).remove("urgency");
            return Reply.json(root.toString());
        });

        DecisionOutcome outcome = typesafe("raw.typesafe.missing-one");

        assertThat(outcome.answer("urgency", null).isFailed()).isTrue();
        assertThat(outcome.yesNo("billing").isUsable()).isTrue();
    }

    private static final String MANY = String.join("\n", "---", "version: 1", "role: classification",
            "vendor: openai", "model: gpt-6-luna", "variables: [items]", "questions:", "  q:", "    type: yes-no",
            "    for-each: items", "---", "## State", "fixed state", "", "## Question q",
            "Is {{item.name}} fine?", "");

    private static List<Map<String, Object>> items(int count) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(Map.of("key", "k" + i, "name", "item " + i));
        }
        return items;
    }

    private void writePrompt(String name, String content) throws IOException {
        Files.createDirectories(PROMPTS.resolve("test"));
        Files.writeString(PROMPTS.resolve("test/" + name + ".md"), content);
    }

    @Test
    void aFailingRequestAmongSeveralFailsTheDecisionAndLogsEveryRequest() throws IOException {
        writePrompt("failing-second", MANY);
        AtomicInteger count = new AtomicInteger();
        OPENAI.respondWith(r -> count.getAndIncrement() == 0 ? DecisionWire.openAiAnswers(r)
                : Reply.status(400, "{\"error\":{\"message\":\"Invalid value for questions[3].name\"}}"));

        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("test/failing-second", Map.of("items", items(401)),
                CallContext.of("raw.openai.failing-second")))).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_REQUEST_INVALID");

        var rows = jdbc.sql("SELECT id, parent_call_id, status, parameters ->> 'split' AS split FROM llm_call "
                + "WHERE purpose = 'raw.openai.failing-second' ORDER BY started_at, id").query().listOfRows();
        assertThat(rows).extracting(r -> r.get("status")).containsExactly("SUCCEEDED", "ERROR");
        assertThat(rows).extracting(r -> r.get("split")).containsExactly("1/2", "2/2");
        assertThat(rows.get(1).get("parent_call_id")).isEqualTo(rows.get(0).get("id"));
    }

    @Test
    void openAiRejectionAsTooLargeHalvesTheRequestAndEveryRequestIsLogged() {
        AtomicInteger count = new AtomicInteger();
        OPENAI.respondWith(r -> count.getAndIncrement() == 0
                ? Reply.status(400, "{\"error\":{\"message\":\"The request is too large: context length exceeded\","
                        + "\"type\":\"invalid_request_error\"}}")
                : DecisionWire.openAiAnswers(r));

        DecisionOutcome outcome = openai("raw.openai.too-large");

        List<Integer> sizes = OPENAI.requests().stream().map(r -> DecisionWire.body(r).get("questions").size())
                .toList();
        assertThat(sizes.get(0)).isEqualTo(3);
        assertThat(sizes.subList(1, sizes.size())).hasSize(2).allMatch(n -> n < 3);
        assertThat(sizes.subList(1, sizes.size()).stream().mapToInt(Integer::intValue).sum()).isEqualTo(3);
        assertThat(outcome.complete()).isTrue();
        var statuses = jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'raw.openai.too-large' "
                + "ORDER BY started_at, id").query(String.class).list();
        assertThat(statuses).containsExactly("ERROR", "SUCCEEDED", "SUCCEEDED");
        assertThat(storedResponse("raw.openai.too-large").get("status").asInt()).isEqualTo(400);
    }

    private static final String LOCAL = String.join("\n", "---", "version: 1", "role: classification",
            "vendor: typesafe", "model: jev-1.14.0", "variables: [tags]", "questions:", "  same:", "    type: choice",
            "    options-from: tags", "    option-name: \"{{key}}\"", "    options: { NEW: none of them }",
            "    abstain: NEW", "  ok:", "    type: yes-no", "---", "## State", "text {{tags.size}}", "",
            "## Question same", "Which tag?", "", "## Question ok", "Fine?", "");

    @Test
    void aChoiceWithoutRealOptionsIsAnsweredLocallyAndTheRestIsStillSent() throws IOException {
        writePrompt("local-choice", LOCAL.replace("text {{tags.size}}", "some text {{#tags}}{{key}}{{/tags}}"));

        DecisionOutcome outcome = gateway.decide(DecisionCall.of("test/local-choice", Map.of("tags", List.of()),
                CallContext.of("raw.typesafe.local")));

        var same = (DecisionAnswer.Choice) outcome.choice("same");
        assertThat(same.option()).isEqualTo("NEW");
        assertThat(same.local()).isTrue();
        assertThat(same.abstained()).isTrue();
        assertThat(same.accepted()).isFalse();
        assertThat(outcome.yesNo("ok").isUsable()).isTrue();
        assertThat(TYPESAFE.requests()).hasSize(1);
        assertThat(DecisionWire.body(TYPESAFE.requests().get(0)).get("questions").propertyNames())
                .containsExactly("ok");
        var row = jdbc.sql("SELECT result::text AS result, request::text AS request FROM llm_call WHERE purpose = "
                + "'raw.typesafe.local'").query().singleRow();
        assertThat((String) row.get("result")).contains("\"local\": true");
        assertThat((String) row.get("request")).contains("decidedLocally");
    }

    @Test
    void aDecisionOfOnlyLocalQuestionsSendsNothingAndStillLeavesOneRow() throws IOException {
        writePrompt("all-local", String.join("\n", "---", "version: 1", "role: classification", "vendor: typesafe",
                "model: jev-1.14.0", "variables: [tags, text]", "questions:", "  same:", "    type: choice",
                "    options-from: tags", "    option-name: \"{{key}}\"", "    options: { NEW: none of them }",
                "    abstain: NEW", "---", "## State", "{{text}}", "", "## Question same", "Which tag?", ""));

        DecisionOutcome outcome = gateway.decide(DecisionCall.of("test/all-local",
                Map.of("tags", List.of(), "text", "t"), CallContext.of("raw.typesafe.all-local")));

        assertThat(TYPESAFE.requests()).isEmpty();
        assertThat(outcome.choice("same").isLocal()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = 'raw.typesafe.all-local'")
                .query(Integer.class).single()).isEqualTo(1);
    }
}
