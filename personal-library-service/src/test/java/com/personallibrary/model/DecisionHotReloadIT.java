package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/** Decision files are hot-reloaded like prompts: a threshold edit is a new revision with a new outcome. */
class DecisionHotReloadIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    PromptRepository prompts;
    @Autowired
    JdbcClient jdbc;

    private static String file(int version, double acceptAt, String questionBody) {
        return String.join("\n", "---", "version: " + version, "role: classification", "vendor: typesafe",
                "model: jev-1.14.0", "variables: [text]", "questions:", "  ok:", "    type: yes-no",
                "    accept-at: " + acceptAt, "---", "## State", "{{text}}", "", "## Question ok", questionBody, "");
    }

    private DecisionOutcome decide() {
        return gateway.decide(DecisionCall.of("test/hot-decision", Map.of("text", "t"), CallContext.of("it.hot")));
    }

    @Test
    void editingAcceptAtGivesANewRevisionAndANewAcceptance() {
        PROMPTS.write("test/hot-decision.md", file(1, 0.9, "Is it fine?"));
        DecisionOutcome before = decide();

        PROMPTS.write("test/hot-decision.md", file(2, 0.5, "Is it fine?"));
        DecisionOutcome after = decide();

        assertThat(before.yesNo("ok").accepted()).isFalse();
        assertThat(after.yesNo("ok").accepted()).isTrue();
        assertThat(before.promptVersion()).isEqualTo(1);
        assertThat(after.promptVersion()).isEqualTo(2);
        assertThat(after.revisionId()).isNotEqualTo(before.revisionId());
        assertThat(prompts.revisions("test/hot-decision")).extracting(PromptRevision::version).contains(1, 2);
        assertThat(jdbc.sql("SELECT prompt_revision_id FROM llm_call WHERE id = :id").param("id", after.callId())
                .query(java.util.UUID.class).single()).isEqualTo(after.revisionId());
        assertThat(jdbc.sql("SELECT parameters #>> '{thresholds,ok,acceptAt}' FROM llm_call WHERE id = :id")
                .param("id", after.callId()).query(String.class).single()).isEqualTo("0.5");
    }

    @Test
    void anInvalidEditKeepsTheLastValidRevisionAndReportsTheError() {
        PROMPTS.write("test/hot-decision.md", file(3, 0.5, "Is it fine?"));
        DecisionOutcome good = decide();

        // accept-at outside 0..1 and a template that does not compile
        PROMPTS.write("test/hot-decision.md", file(4, 1.5, "Is it {{#open}} fine?"));
        DecisionOutcome stillGood = decide();

        assertThat(stillGood.promptVersion()).isEqualTo(3);
        assertThat(stillGood.revisionId()).isEqualTo(good.revisionId());
        PromptStatus status = prompts.status("test/hot-decision");
        assertThat(status.error()).contains("accept-at must be a number between 0 and 1");
        assertThat(status.active().version()).isEqualTo(3);
    }

    @Test
    void aTemplateThatDoesNotCompileIsInvalid() {
        PROMPTS.write("test/hot-decision.md", file(5, 0.5, "Is it fine?"));
        decide();
        PROMPTS.write("test/hot-decision.md", file(6, 0.5, "Is it {{#open}} fine?"));

        PromptStatus status = prompts.status("test/hot-decision");

        assertThat(status.error()).contains("does not compile");
        assertThat(status.active().version()).isEqualTo(5);
    }

    @Test
    void undeclaredVariablesAndUnknownVendorsAreInvalid() {
        PROMPTS.write("test/hot-decision.md", file(7, 0.5, "Is it fine?"));
        decide();
        PROMPTS.write("test/hot-decision.md",
                file(8, 0.5, "Is {{nobody}} fine?").replace("vendor: typesafe", "vendor: anthropic"));

        PromptStatus status = prompts.status("test/hot-decision");

        assertThat(status.error()).contains("vendor 'anthropic' does not serve the classification role");
        assertThat(status.active().version()).isEqualTo(7);
    }
}
