package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.personallibrary.model.PromptValidator;

import tools.jackson.databind.json.JsonMapper;

class PromptRenderingTest {

    @Test
    void rendersVariablesWithoutHtmlEscaping() {
        String out = PromptTemplates.render("Q: {{question}}", Map.of("question", "a < b & \"c\""));

        assertThat(out).isEqualTo("Q: a < b & \"c\"");
    }

    @Test
    void renderedTextNeverCarriesALoneSurrogateOrNul() {
        String out = PromptTemplates.render("Q: {{q}}", Map.of("q", "a\uD835b\0c𝜎"));

        assertThat(out).isEqualTo("Q: a�bc𝜎");
    }

    @Test
    void rendersSectionsOverLists() {
        String out = PromptTemplates.render("{{#passages}}[{{label}}] {{text}}\n{{/passages}}",
                Map.of("passages", List.of(Map.of("label", "P1", "text", "one"), Map.of("label", "P2", "text", "two"))));

        assertThat(out).isEqualTo("[P1] one\n[P2] two\n");
    }

    @Test
    void aVariableTheTemplateReadsButTheCallerOmittedFails() {
        assertThatThrownBy(() -> PromptTemplates.render("{{undeclared}}", Map.of())).isInstanceOf(RuntimeException.class)
                .hasMessageContaining("undeclared");
    }

    @Test
    void splitsSystemAndUserSections() {
        var sections = PromptTemplates.sections("preamble\n## System\nBe brief.\n\n## User\nAsk {{x}}\n");

        assertThat(sections.system()).isEqualTo("Be brief.");
        assertThat(sections.user()).isEqualTo("Ask {{x}}");
    }

    @Test
    void aBodyWithoutHeadingsIsOneUserMessage() {
        var sections = PromptTemplates.sections("Just a question {{x}}");

        assertThat(sections.system()).isEmpty();
        assertThat(sections.user()).isEqualTo("Just a question {{x}}");
    }

    @Test
    void headingsWithoutAUserSectionAreRejected() {
        assertThatThrownBy(() -> PromptTemplates.sections("## System\nOnly system"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("## User");
    }

    @Test
    void variablesUsedIgnoresSectionItemsCommentsAndClosers() {
        var used = PromptTemplates.variablesUsed(
                "{{a}} {{{b}}} {{#items}}{{name}} {{.}}{{/items}} {{! note }} {{c.d}} {{^e}}x{{/e}}");

        assertThat(used).containsExactlyInAnyOrder("a", "b", "items", "c", "e");
    }

    @Test
    void validatorFlagsUndeclaredAndUnusedVariables() {
        var validator = new GenerationPromptValidator(JsonMapper.builder().build());

        var problems = validator.problems(new PromptValidator.Draft("x", Map.of(),
                "## User\n{{used}} {{undeclared}}", List.of("used", "unused"), path -> java.util.Optional.empty()));

        assertThat(problems).anyMatch(p -> p.contains("{{undeclared}}"))
                .anyMatch(p -> p.contains("'unused'"));
    }

    @Test
    void validatorChecksEffortMaxTokensAndSchemaFile() {
        var validator = new GenerationPromptValidator(JsonMapper.builder().build());

        var problems = validator.problems(new PromptValidator.Draft("x",
                Map.of("effort", "turbo", "max-tokens", 0, "output-schema", "schemas/none.json"),
                "text", List.of(), path -> java.util.Optional.empty()));

        assertThat(problems).hasSize(3);
    }
}
