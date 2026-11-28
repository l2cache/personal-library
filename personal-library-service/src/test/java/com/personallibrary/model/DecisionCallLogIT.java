package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.personallibrary.AbstractIntegrationTest;

/** A decision leaves a DECISION row with prompt revision, thresholds, request and typed result. */
class DecisionCallLogIT extends AbstractIntegrationTest {

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    LlmCallQueries queries;
    @Autowired
    PromptRepository prompts;
    @Autowired
    JdbcClient jdbc;

    @Test
    void pingDecisionOnTheStubLeavesOneDecisionRow() {
        DecisionOutcome outcome = gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", "I was charged twice for my subscription. Please refund the extra charge today."),
                CallContext.of("it.call-log")));

        LlmCallDetail row = queries.find(outcome.callId()).orElseThrow();
        assertThat(row.role()).isEqualTo("classification");
        assertThat(row.mode()).isEqualTo("DECISION");
        assertThat(row.status()).isEqualTo("SUCCEEDED");
        assertThat(row.promptId()).isEqualTo("system/ping-decision");
        assertThat(row.promptVersion()).isEqualTo(1);
        assertThat(row.promptRevisionId()).isEqualTo(prompts.get("system/ping-decision").revisionId());
        assertThat(row.vendorRequested()).isEqualTo("typesafe");
        assertThat(row.modelRequested()).isEqualTo("jev-1.14.0");
        assertThat(row.vendor()).isEqualTo("stub");
        assertThat(row.model()).isEqualTo("stub");
        assertThat(row.inputTokens()).isPositive();

        assertThat(row.parameters()).containsEntry("split", "1/1").containsKey("thresholds");
        @SuppressWarnings("unchecked")
        Map<String, Object> thresholds = (Map<String, Object>) row.parameters().get("thresholds");
        assertThat(thresholds).containsOnlyKeys("billing", "tone", "urgency");
        @SuppressWarnings("unchecked")
        Map<String, Object> billing = (Map<String, Object>) thresholds.get("billing");
        assertThat(((Number) billing.get("acceptAt")).doubleValue()).as("thresholds of the requested vendor")
                .isEqualTo(0.7);

        assertThat(row.request()).containsKeys("decisionId", "state", "questions");
        assertThat((java.util.List<?>) row.request().get("questions")).hasSize(3);
        @SuppressWarnings("unchecked")
        Map<String, Object> answers = (Map<String, Object>) row.result().get("answers");
        assertThat(answers).containsOnlyKeys("billing", "tone", "urgency");
        @SuppressWarnings("unchecked")
        Map<String, Object> tone = (Map<String, Object>) answers.get("tone");
        assertThat(tone).containsKeys("option", "confidence", "probabilities", "accepted");
        assertThat(row.response()).containsKey("model");
    }

    @Test
    void theRowIsFoundByThePromptAndRoleFilters() {
        gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", "hello"),
                CallContext.of("it.call-log.filter")));

        var page = queries.list(new LlmCallFilter("it.call-log.filter", "system/ping-decision", "classification", null,
                null, null, null, null, null, null, null), null, 10);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).mode()).isEqualTo("DECISION");
    }
}
