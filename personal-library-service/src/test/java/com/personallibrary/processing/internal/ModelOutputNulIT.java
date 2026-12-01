package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.processing.SectionTree;

import org.junit.jupiter.api.Test;

/** A model that answers with U+0000 in a JSON string must not fail the stage that stores the answer. */
class ModelOutputNulIT extends AbstractSectionIT {

    @Test
    void aNulInTheParsedContentsNeverReachesTheDatabase() throws Exception {
        controls.nulInTocParse = true;
        UUID id = upload(TocBooks.contentsAtBack("model-nul-" + System.nanoTime(), true));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(titles(tree)).contains("Chapter 1 Memory", "1.1 Short term memory");
        assertThat(jobStatuses(id).values()).containsOnly("DONE");
    }
}
