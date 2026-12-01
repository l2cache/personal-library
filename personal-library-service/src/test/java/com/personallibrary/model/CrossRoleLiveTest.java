package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;

/**
 * Cross-role smoke ({@code .\gradlew.bat liveTest}): one generation prompt and one decision file on each vendor of its
 * role, as a role switch sends them. A test skips itself when its key variable is missing.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class CrossRoleLiveTest extends AbstractIntegrationTest {

    private static final String MESSAGE = "I was charged twice for my subscription this month. Please refund the extra "
            + "charge today.";

    @Autowired
    GenerationGateway generation;
    @Autowired
    ClassificationGateway classification;

    private void generationOn(String vendor) {
        GenerationResult r = generation.complete(PromptCall.of("system/ping", Map.of("word", "pong"),
                CallContext.of("live.cross-role.generation")).withOverrides(ModelOverride.model(vendor, null)));
        assertThat(r.model().vendor()).isEqualTo(vendor);
        assertThat(r.model().substituted()).isFalse();
        assertThat(r.text()).isNotBlank();
    }

    private void decisionOn(String vendor) {
        DecisionOutcome r = classification.decide(DecisionCall.of("system/ping-decision", Map.of("message", MESSAGE),
                CallContext.of("live.cross-role.decision")).withOverrides(ModelOverride.model(vendor, null)));
        assertThat(r.resolved().vendor()).isEqualTo(vendor);
        assertThat(r.resolved().substituted()).isFalse();
        assertThat(r.answer("billing", null)).isInstanceOf(DecisionAnswer.YesNo.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void generationOnAnthropic() {
        generationOn("anthropic");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void generationOnOpenAi() {
        generationOn("openai");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_TYPESAFE_API_KEY", matches = ".+")
    void decisionOnTypeSafe() {
        decisionOn("typesafe");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void decisionOnOpenAi() {
        decisionOn("openai");
    }
}
