package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** The merge decision is strict: what a model must not call "the same" is spelled out and the threshold is high. */
class MergeConceptsPromptTest {

    private static String file() throws Exception {
        try (var in = new ClassPathResource("prompts/knowledge/merge-concepts.md").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theFileSaysThatNarrowerWiderRelatedAndWordSharingConceptsAreNotTheSame() throws Exception {
        String text = file();
        assertThat(text).contains("version: 2").contains("narrower or a wider concept").contains("related concept")
                .contains("shares a word").contains("lambda with receiver").contains("when in doubt the answer is NEW");
    }

    @Test
    void aMergeIsAcceptedAtZeroPointSevenFiveForEveryVendor() throws Exception {
        String text = file();
        assertThat(text).contains("accept-at: 0.75").contains("accept-at-by-vendor: { openai: 0.75 }")
                .doesNotContain("accept-at: 0.6");
        assertThat(KnowledgeRules.SHORTLIST_FLOOR).isGreaterThanOrEqualTo(0.5);
    }
}
