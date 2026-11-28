package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;

/**
 * Opt-in smoke test against TypeSafe System One ({@code .\gradlew.bat liveTest}, key in {@code PL_TYPESAFE_API_KEY}):
 * the ping decision with its yes-no, choice and score question on the pinned model.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class TypeSafeDecisionLiveTest extends AbstractIntegrationTest {

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_TYPESAFE_API_KEY", matches = ".+")
    void pingDecisionOnJev() {
        DecisionOutcome outcome = gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionLiveSupport.MESSAGE), CallContext.of("live.typesafe.decision")));

        Map<String, Object> row = jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", outcome.callId())
                .query().singleRow();
        DecisionLiveSupport.assertAllThreeTypes(outcome, "typesafe", row);
        assertThat(outcome.model()).isEqualTo("jev-1.14.0");
        assertThat(row).containsEntry("model_requested", "jev-1.14.0").containsEntry("model", "jev-1.14.0");
        assertThat((Integer) row.get("input_tokens")).isPositive();
    }
}
