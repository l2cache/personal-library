package com.personallibrary.model.internal;

import static com.personallibrary.model.internal.DecisionFiles.file;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The frontmatter is YAML 1.2 core schema: names that look like YAML 1.1 literals stay what they were written as. */
class PromptYamlCoreSchemaTest {

    private static String body(String question) {
        return "## State\nx\n\n## Question " + question + "\nq?\n";
    }

    private static List<String> optionNames(String options) {
        String file = file("questions:\n  q:\n    type: choice\n    options: { " + options + " }\n", body("q"));
        return List.copyOf(DecisionFiles.spec(file).questions().get("q").options().keySet());
    }

    @Test
    void yesNoOnOffStayTextAsOptionNames() {
        assertThat(optionNames("YES: a, NO: b, on: c, off: d, y: e, n: f, no: g, yes: h"))
                .containsExactly("YES", "NO", "on", "off", "y", "n", "no", "yes");
    }

    @Test
    void bareTrueFalseNullAndNumberKeysAreRefusedNotConverted() {
        for (String key : List.of("true", "false", "null", "12", "1e3")) {
            String yaml = "questions:\n  q:\n    type: choice\n    options: { " + key + ": a, B: b }\n";
            assertThatThrownBy(() -> DecisionFiles.parse(file(yaml, body("q")))).as(key)
                    .isInstanceOf(PromptFileParser.FormatException.class).hasMessageContaining("put it in quotes");
        }
    }

    @Test
    void quotedTrueAndFalseWork() {
        assertThat(optionNames("\"true\": a, \"false\": b")).containsExactly("true", "false");
    }

    @Test
    void criteriaYesAndNoAreTheTextKeys() {
        String file = file("questions:\n  q:\n    type: yes-no\n    criteria:\n      yes: Y\n      no: N\n", body("q"));
        var q = DecisionFiles.spec(file).questions().get("q");
        assertThat(q.criteriaYes()).isEqualTo("Y");
        assertThat(q.criteriaNo()).isEqualTo("N");
    }

    @Test
    void criteriaWithBooleanKeysAreRefused() {
        String file = file("questions:\n  q:\n    type: yes-no\n    criteria: { true: Y, false: N }\n", body("q"));
        assertThatThrownBy(() -> DecisionFiles.parse(file)).isInstanceOf(PromptFileParser.FormatException.class);
    }

    @Test
    void numericLookingNamesStayExactlyAsWritten() {
        assertThat(optionNames("007: a, 1_0: b, ~: c, 1:30: d, 2024-01-05: e, 0x1F: f"))
                .containsExactly("007", "1_0", "~", "1:30", "2024-01-05", "0x1F");
    }

    @Test
    void quotedNumericNamesStayExactlyAsWritten() {
        assertThat(optionNames("\"007\": a, \"1_0\": b, \"~\": c, \"1:30\": d")).containsExactly("007", "1_0", "~", "1:30");
    }

    @Test
    void datesAndUnderscoreNumbersAreText() {
        var parsed = PromptFileParser.parse("---\nd: 2024-01-05\nu: 1_0\nt: 1:30\nn: no\nv: 7\n---\nb");
        assertThat(parsed.frontmatter()).containsEntry("d", "2024-01-05").containsEntry("u", "1_0")
                .containsEntry("t", "1:30").containsEntry("n", "no").containsEntry("v", 7);
    }

    @Test
    void levelLabelsAndAbstainMustBeText() {
        String numeric = file("questions:\n  q:\n    type: score\n    levels: [ { label: 7 }, { label: b } ]\n", body("q"));
        assertThat(DecisionFiles.problems(numeric)).anyMatch(p -> p.contains("level label must be text"));
        String quotedNo = file("questions:\n  q:\n    type: score\n    levels: [ { label: no }, { label: yes } ]\n", body("q"));
        assertThat(DecisionFiles.spec(quotedNo).questions().get("q").levels()).extracting(DecisionSpec.Level::label)
                .containsExactly("no", "yes");
        String abstain = file("questions:\n  q:\n    type: choice\n    options: { A: a, B: b }\n    abstain: 7\n", body("q"));
        assertThat(DecisionFiles.problems(abstain)).anyMatch(p -> p.contains("abstain must be the text"));
    }

    @Test
    void duplicateMappingKeysAreRejected() {
        assertThatThrownBy(() -> PromptFileParser.parse("---\nversion: 1\nversion: 2\n---\nbody"))
                .isInstanceOf(PromptFileParser.FormatException.class);
        String file = file("questions:\n  q:\n    type: choice\n    options: { A: a, A: b }\n", body("q"));
        assertThatThrownBy(() -> DecisionFiles.parse(file)).isInstanceOf(PromptFileParser.FormatException.class);
    }

    @Test
    void shippedPromptFilesLoadWithTheirOriginalValues() throws Exception {
        for (String name : List.of("system/ping", "system/ping-decision", "catalog/identify-book")) {
            String text = new String(getClass().getResourceAsStream("/prompts/" + name + ".md").readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            var fm = PromptFileParser.parse(text).frontmatter();
            assertThat(fm.get("version")).isInstanceOf(Integer.class);
            assertThat(fm.get("variables")).isInstanceOf(java.util.List.class);
            assertThat(fm.get("role")).isIn("generation", "classification");
            if (fm.get("output-schema") != null) {
                assertThat(getClass().getResource("/prompts/" + fm.get("output-schema"))).isNotNull();
            }
        }
    }
}
