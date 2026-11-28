package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.personallibrary.AbstractIntegrationTest;

/** Every prompt file shipped with the application is valid, renderable and answerable by the stub vendor. */
class PromptContractTest extends AbstractIntegrationTest {

    @Autowired
    PromptRepository prompts;
    @Autowired
    List<StubResponder> responders;
    @Autowired
    GenerationGateway generation;

    @Test
    void everyShippedPromptParsesAndValidates() {
        List<PromptStatus> shipped = prompts.list().stream().filter(s -> !s.id().startsWith("test/")).toList();

        assertThat(shipped).isNotEmpty();
        assertThat(shipped).allSatisfy(s -> assertThat(s.error()).as(s.id()).isNull());
    }

    @Test
    void everyGenerationPromptHasAStubResponder() {
        var answered = responders.stream().map(StubResponder::promptId).collect(Collectors.toSet());

        prompts.list().stream().filter(s -> s.active() != null && s.active().role() == ModelRole.GENERATION)
                .filter(s -> !s.id().startsWith("test/"))
                .forEach(s -> assertThat(answered).as("stub responder for " + s.id()).contains(s.id()));
    }

    @Test
    void everyGenerationPromptRendersWithSampleVariablesAndRunsOnTheStub() {
        for (PromptStatus status : prompts.list()) {
            PromptDocument doc = status.active();
            if (doc == null || doc.role() != ModelRole.GENERATION || doc.id().startsWith("test/")) {
                continue;
            }
            Map<String, Object> variables = new HashMap<>();
            doc.variables().forEach(v -> variables.put(v, "sample " + v));

            GenerationResult result = generation.complete(PromptCall.of(doc.id(), variables,
                    CallContext.of("test.contract")));

            assertThat(result.text()).as(doc.id()).isNotBlank();
        }
    }
}
