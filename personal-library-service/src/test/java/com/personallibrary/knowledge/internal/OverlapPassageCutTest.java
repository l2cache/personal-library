package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A passage shown to the model is cut to a length; the cut must not split a character outside the BMP. */
class OverlapPassageCutTest {

    @Test
    void aPassageCutInTheMiddleOfASurrogatePairKeepsNoHalf() {
        // the symbol starts at the last unit before the limit, so a plain substring would keep only its first half
        String passage = "x".repeat(KnowledgeRules.PASSAGE_CHARS - 1) + "𝜎" + "tail";

        String cut = OverlapStage.cut(passage);

        assertThat(cut).isEqualTo("x".repeat(KnowledgeRules.PASSAGE_CHARS - 1));
        assertThat(cut.chars().noneMatch(c -> Character.isSurrogate((char) c))).isTrue();
    }
}
