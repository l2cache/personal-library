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
    @Autowired
    ClassificationGateway classification;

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
            // a variable the template iterates ({{#passages}}) is a list of sample items
            java.util.Set<String> lists = new java.util.HashSet<>();
            java.util.regex.Matcher sections = java.util.regex.Pattern.compile("\\{\\{#(\\w+)\\}\\}").matcher(doc.body());
            while (sections.find()) {
                lists.add(sections.group(1));
            }
            doc.variables().forEach(v -> variables.put(v, lists.contains(v)
                    ? List.of(new SampleItem("k1"), new SampleItem("k2")) : "sample " + v));

            GenerationResult result = generation.complete(PromptCall.of(doc.id(), variables,
                    CallContext.of("test.contract")));

            assertThat(result.text()).as(doc.id()).isNotBlank();
        }
    }

    /** Any key of a sample item answers with a text, so a decision file renders without knowing its item fields. */
    private static final class SampleItem extends java.util.AbstractMap<String, Object> {
        private final String key;
        private final boolean nested;

        SampleItem(String key) {
            this(key, false);
        }

        private SampleItem(String key, boolean nested) {
            this.key = key;
            this.nested = nested;
        }

        private List<SampleItem> candidates() {
            return List.of(new SampleItem("c1", true), new SampleItem("c2", true));
        }

        @Override
        public boolean containsKey(Object name) {
            return true;
        }

        @Override
        public Object get(Object name) {
            if ("key".equals(name)) {
                return key;
            }
            return "candidates".equals(name) && !nested ? candidates() : "sample " + name;
        }

        @Override
        public java.util.Set<Entry<String, Object>> entrySet() {
            java.util.Set<Entry<String, Object>> all = new java.util.LinkedHashSet<>();
            all.add(Map.entry("key", key));
            for (String field : List.of("name", "label", "description", "id", "summary")) {
                all.add(Map.entry(field, "sample " + field + " " + key));
            }
            if (!nested) {
                all.add(Map.entry("candidates", candidates()));
            }
            return all;
        }
    }

    @Test
    void everyDecisionFileHasAStubDeciderOrRunsOnTheGenericStubWithSampleVariables() {
        var decisions = prompts.list().stream()
                .filter(s -> s.active() != null && s.active().role() == ModelRole.CLASSIFICATION)
                .filter(s -> !s.id().startsWith("test/")).toList();

        assertThat(decisions).as("at least the ping decision ships").isNotEmpty();
        for (PromptStatus status : decisions) {
            PromptDocument doc = status.active();
            Map<String, Object> variables = new HashMap<>();
            Object questions = doc.frontmatter().get("questions");
            java.util.Set<String> lists = new java.util.HashSet<>();
            ((Map<?, ?>) questions).values().forEach(q -> {
                Object forEach = ((Map<?, ?>) q).get("for-each");
                if (forEach != null) {
                    lists.add(String.valueOf(forEach));
                }
                Object optionsFrom = ((Map<?, ?>) q).get("options-from");
                if (optionsFrom != null) {
                    lists.add(String.valueOf(optionsFrom));
                }
            });
            java.util.regex.Matcher iterated = java.util.regex.Pattern.compile("\\{\\{#(\\w+)\\}\\}")
                    .matcher(doc.body());
            while (iterated.find()) {
                lists.add(iterated.group(1));
            }
            doc.variables().forEach(v -> variables.put(v, lists.contains(v)
                    ? List.of(new SampleItem("k1"), new SampleItem("k2")) : "sample " + v));

            DecisionOutcome outcome = classification.decide(DecisionCall.of(doc.id(), variables,
                    CallContext.of("test.contract")));

            assertThat(outcome.answers()).as(doc.id()).isNotEmpty();
            assertThat(outcome.promptVersion()).isEqualTo(doc.version());
        }
    }

    @Test
    void shippedDecisionFilesRequestAVendorThatServesClassification() {
        prompts.list().stream().filter(s -> s.active() != null && s.active().role() == ModelRole.CLASSIFICATION)
                .filter(s -> !s.id().startsWith("test/"))
                .forEach(s -> assertThat(List.of("typesafe", "openai", "stub")).as(s.id())
                        .contains(s.active().vendor()));
    }
}
