package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/** The classification gateway on the stub vendor: typed answers, thresholds, splitting, refusals, failures. */
class DecisionGatewayIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    private static final String SCRIPTED = """
            ---
            version: 1
            role: classification
            vendor: typesafe
            model: jev-1.14.0
            variables: [text, items]
            questions:
              tag:
                type: yes-no
                for-each: items
                accept-at: 0.7
                accept-at-by-vendor: { openai: 0.9 }
              kind:
                type: choice
                for-each: items
                options: { A: First, B: Second, NONE: Neither }
                abstain: NONE
                accept-at: 0.6
              level:
                type: score
                levels:
                  - { label: low, description: Not much }
                  - { label: mid, description: Some }
                  - { label: high, description: A lot }
                min-level: 1
                accept-at: 0.5
            ---
            ## State
            {{text}}

            ## Question tag
            Does {{item.name}} apply?

            ## Question kind
            Which kind is {{item.name}}?

            ## Question level
            How much?
            """;

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @BeforeAll
    static void writeFiles() {
        PROMPTS.write("test/scripted.md", SCRIPTED);
    }

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void resetScript() {
        TestDeciders.script = r -> Map.of();
    }

    private static List<Map<String, Object>> items(int count) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(Map.of("key", "i" + i, "name", "item " + i));
        }
        return items;
    }

    private DecisionOutcome decide(String purpose, int items) {
        return gateway.decide(DecisionCall.of("test/scripted", Map.of("text", "some text", "items", items(items)),
                CallContext.of(purpose)));
    }

    @Test
    void typedAnswersCarryThresholdsFromTheFileAndAreAddressedByItemKey() {
        TestDeciders.script = r -> {
            Map<String, StubDecider.Verdict> v = new HashMap<>();
            v.put("tag#i0", StubDecider.yes(0.9));
            v.put("tag#i1", StubDecider.yes(0.6));
            v.put("kind#i0", StubDecider.choose(List.of("A", "B", "NONE"), "B", 0.8));
            v.put("kind#i1", StubDecider.choose(List.of("A", "B", "NONE"), "NONE", 0.9));
            v.put("level", StubDecider.score(List.of(0.1, 0.2, 0.7)));
            return v;
        };

        DecisionOutcome outcome = decide("it.typed", 2);

        assertThat(outcome.yesNo("tag", "i0")).isEqualTo(new DecisionAnswer.YesNo(0.9, true));
        assertThat(outcome.yesNo("tag", "i1")).isEqualTo(new DecisionAnswer.YesNo(0.6, false));
        assertThat(outcome.acceptedItems("tag")).containsExactly("i0");
        assertThat(outcome.itemKeys("tag")).containsExactly("i0", "i1");

        var b = (DecisionAnswer.Choice) outcome.choice("kind", "i0");
        assertThat(b.option()).isEqualTo("B");
        assertThat(b.accepted()).isTrue();
        assertThat(b.probabilities().keySet()).containsExactly("A", "B", "NONE");
        var none = (DecisionAnswer.Choice) outcome.choice("kind", "i1");
        assertThat(none.abstained()).isTrue();
        assertThat(none.accepted()).isFalse();

        var level = (DecisionAnswer.Score) outcome.score("level");
        assertThat(level.nearestLevel()).isEqualTo(2);
        assertThat(level.levelLabel()).isEqualTo("high");
        assertThat(level.value()).isEqualTo(0.2 + 1.4);
        assertThat(level.accepted()).isTrue();

        assertThat(outcome.model()).isEqualTo("stub");
        assertThat(outcome.resolved().vendorRequested()).isEqualTo("typesafe");
        assertThat(outcome.promptVersion()).isEqualTo(1);
        assertThat(outcome.usage().input()).isPositive();
        assertThat(outcome.callIds()).hasSize(1);
    }

    @Test
    void askingForAnswerOfTheWrongTypeOrAnUnknownQuestionFails() {
        DecisionOutcome outcome = decide("it.wrong-type", 1);

        assertThatThrownBy(() -> outcome.yesNo("level")).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("DECISION_QUESTION_TYPE");
        assertThatThrownBy(() -> outcome.yesNo("tag", "nope")).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_QUESTION_UNKNOWN");
    }

    @Test
    void aRefusalIsReportedAndNeverAccepted() {
        TestDeciders.script = r -> Map.of("tag#i0", StubDecider.refuse("policy"));

        DecisionOutcome outcome = decide("it.refusal", 1);

        assertThat(outcome.yesNo("tag", "i0")).isEqualTo(new DecisionAnswer.Refused("policy"));
        assertThat(outcome.accepted("tag", "i0")).isFalse();
        var row = jdbc.sql("SELECT result FROM llm_call WHERE id = :id").param("id", outcome.callId())
                .query(String.class).single();
        assertThat(row).contains("\"refused\": true").contains("policy");
    }

    @Test
    void moreThanFourHundredQuestionsAreSplitAndEveryRequestIsLogged() {
        // 200 items x 2 questions + 1 = 401 questions: 400 in the first request, 1 in the second.
        DecisionOutcome outcome = decide("it.split", 200);

        assertThat(outcome.answers()).hasSize(401);
        assertThat(outcome.callIds()).hasSize(2);
        var rows = jdbc.sql("SELECT id, parent_call_id, parameters ->> 'split' AS split, mode FROM llm_call "
                + "WHERE purpose = 'it.split' ORDER BY started_at, id").query().listOfRows();
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(r -> r.get("split")).containsExactly("1/2", "2/2");
        assertThat(rows).extracting(r -> r.get("mode")).containsOnly("DECISION");
        assertThat(rows.get(0).get("parent_call_id")).isNull();
        assertThat(rows.get(1).get("parent_call_id")).isEqualTo(rows.get(0).get("id"));
        assertThat(outcome.callId()).isEqualTo(rows.get(0).get("id"));
        assertThat(outcome.answers().keySet()).as("answers keep the order of the file").first().isEqualTo("tag#i0");
    }

    @Test
    void anEmptyListStillLeavesOneRow() {
        DecisionOutcome outcome = decide("it.empty", 0);

        assertThat(outcome.itemKeys("tag")).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = 'it.empty'").query(Integer.class)
                .single()).isEqualTo(1);
    }

    @Test
    void failuresBeforeAnyVendorRequestAreLogged() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("it.fail.unknown", "PROMPT_NOT_FOUND");
        expected.put("it.fail.role", "PROMPT_WRONG_ROLE");
        expected.put("it.fail.vars", "PROMPT_VARIABLES_MISMATCH");

        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("test/nothing", Map.of(),
                CallContext.of("it.fail.unknown")))).extracting("code").isEqualTo("PROMPT_NOT_FOUND");
        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("system/ping", Map.of("word", "x"),
                CallContext.of("it.fail.role")))).extracting("code").isEqualTo("PROMPT_WRONG_ROLE");
        assertThatThrownBy(() -> gateway.decide(DecisionCall.of("test/scripted", Map.of("text", "t"),
                CallContext.of("it.fail.vars")))).extracting("code").isEqualTo("PROMPT_VARIABLES_MISMATCH");

        expected.forEach((purpose, code) -> {
            var row = jdbc.sql("SELECT status, error, mode, role FROM llm_call WHERE purpose = :p").param("p", purpose)
                    .query().singleRow();
            assertThat(row).containsEntry("status", "ERROR").containsEntry("mode", "DECISION")
                    .containsEntry("role", "classification");
            assertThat((String) row.get("error")).startsWith(code);
        });
    }

    @Test
    void aDecisionFileIsRejectedByTheGenerationGateway(@Autowired GenerationGateway generation) {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("test/scripted", Map.of(),
                CallContext.of("it.generation-on-decision")))).extracting("code").isEqualTo("PROMPT_WRONG_ROLE");
    }
}
