package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;

import org.junit.jupiter.api.Test;

class SectionKindDecisionIT extends AbstractSectionIT {

    @Test
    void oneDecisionPerBookLabelsBibliographyAndIndexAsBackMatter() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("kinds-" + System.nanoTime(), true));
        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND mode = 'DECISION' "
                + "AND prompt_id = 'processing/section-kind'", Integer.class, id)).isEqualTo(1);
        SectionTree tree = tree(id);
        assertThat(section(tree, "Bibliography").kind()).isEqualTo(Kind.BACK_MATTER);
        assertThat(section(tree, "Index").kind()).isEqualTo(Kind.BACK_MATTER);
        assertThat(section(tree, "Chapter 4 Reasoning").kind()).isEqualTo(Kind.CHAPTER);
        assertThat(tree.sections()).allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(KindBasis.DECISION));
    }

    @Test
    void aSecondRunWithTheSameEntriesReusesTheAnswer() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("kinds-again-" + System.nanoTime(), true));
        engine.runUntilIdle();

        runAgain(id, "SECTION_MAP");

        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(calls(id, "SECTION_KIND")).isEqualTo(1);
        assertThat(tree(id).sections()).hasSize(12);
    }
}
