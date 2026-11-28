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
import com.personallibrary.model.ModelOverride;

/**
 * Opt-in smoke test against the OpenAI Decisions API ({@code .\gradlew.bat liveTest}, key in
 * {@code PL_OPENAI_API_KEY}): the same ping decision file as the TypeSafe test, answered by {@code gpt-6-luna}.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class OpenAiDecisionLiveTest extends AbstractIntegrationTest {

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void pingDecisionOnGptLuna() {
        DecisionOutcome outcome = gateway.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionLiveSupport.MESSAGE), CallContext.of("live.openai.decision"))
                .withOverrides(ModelOverride.model("openai", "gpt-6-luna")));

        Map<String, Object> row = jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", outcome.callId())
                .query().singleRow();
        DecisionLiveSupport.assertAllThreeTypes(outcome, "openai", row);
        assertThat(outcome.model()).startsWith("gpt-6-luna");
        assertThat(row).containsEntry("model_requested", "gpt-6-luna");
    }
}
