package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PromptFrontmatterParserTest {

    @Test
    void parsesFrontmatterKeysWithYamlTypesAndTheBody() {
        var parsed = PromptFileParser.parse("""
                ---
                id: answer/compare            # comment
                version: 3
                role: generation
                max-tokens: 16000
                variables: [question, passages]
                ---
                ## User
                Hello {{question}}
                """);

        assertThat(parsed.frontmatter()).containsEntry("id", "answer/compare").containsEntry("version", 3)
                .containsEntry("max-tokens", 16000).containsKey("variables");
        assertThat(parsed.body()).startsWith("## User").contains("{{question}}");
    }

    @Test
    void theBlockClosesOnlyOnALineThatIsExactlyThreeDashes() {
        var parsed = PromptFileParser.parse("---\nversion: 1\nnote: \"a --- b\"\ndash: ----\n---\nbody ---\n");

        assertThat(parsed.frontmatter()).containsEntry("note", "a --- b").containsEntry("dash", "----");
        assertThat(parsed.body()).isEqualTo("body ---\n");
        assertThatThrownBy(() -> PromptFileParser.parse("---\nversion: 1\n--- trailing\nbody\n"))
                .isInstanceOf(PromptFileParser.FormatException.class).hasMessageContaining("exactly '---'");
    }

    @Test
    void acceptsWindowsLineEndingsAndABom() {
        var parsed = PromptFileParser.parse("﻿---\r\nversion: 1\r\n---\r\nbody\r\n");

        assertThat(parsed.frontmatter()).containsEntry("version", 1);
        assertThat(parsed.body()).isEqualTo("body\n");
    }

    @Test
    void rejectsAMissingOrUnclosedFrontmatterBlock() {
        assertThatThrownBy(() -> PromptFileParser.parse("no frontmatter"))
                .isInstanceOf(PromptFileParser.FormatException.class);
        assertThatThrownBy(() -> PromptFileParser.parse("---\nversion: 1\nbody"))
                .isInstanceOf(PromptFileParser.FormatException.class).hasMessageContaining("not closed");
    }

    @Test
    void rejectsInvalidYamlAndNonMappings() {
        assertThatThrownBy(() -> PromptFileParser.parse("---\nversion: [1\n---\nbody"))
                .isInstanceOf(PromptFileParser.FormatException.class).hasMessageContaining("YAML");
        assertThatThrownBy(() -> PromptFileParser.parse("---\n- a\n- b\n---\nbody"))
                .isInstanceOf(PromptFileParser.FormatException.class).hasMessageContaining("mapping");
    }

    @Test
    void doesNotExecuteYamlTags() {
        assertThatThrownBy(() -> PromptFileParser.parse("---\nx: !!java.lang.ProcessBuilder [calc]\n---\nbody"))
                .isInstanceOf(PromptFileParser.FormatException.class);
    }
}
