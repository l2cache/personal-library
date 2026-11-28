package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;

import org.junit.jupiter.api.Test;

class TocParseStageIT extends AbstractSectionIT {

    @Test
    void theStubParsesTheContentsAndTheCallIsLogged() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("parse-" + System.nanoTime(), true));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageSummary(id, "TOC_PARSE")).startsWith("12 entries in 2 levels from PDF pages 29-30");
        Map<String, Object> call = jdbc.queryForMap(
                "SELECT prompt_id, mode, status, role FROM llm_call WHERE book_id = ? AND purpose = 'TOC_PARSE'", id);
        assertThat(call).containsEntry("prompt_id", "processing/toc-parse").containsEntry("status", "SUCCEEDED")
                .containsEntry("role", "generation");
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(1);
    }

    @Test
    void aRunWithTheSameInputDoesNotCallTheModelAgain() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("parse-again-" + System.nanoTime(), true));
        engine.runUntilIdle();
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(1);

        runAgain(id, "TOC_PARSE");

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageSummary(id, "TOC_PARSE")).contains("no model call, 1 batch reused");
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(1);
    }

    @Test
    void anotherInputCallsAgainAndReplacesTheStoredAnswer() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("parse-changed-" + System.nanoTime(), true));
        engine.runUntilIdle();
        jdbc.update("UPDATE stage_model_result SET input_hash = 'other' WHERE book_id = ? AND stage = 'TOC_PARSE'", id);

        runAgain(id, "TOC_PARSE");

        assertThat(calls(id, "TOC_PARSE")).isEqualTo(2);
        // the merged entries and the answer of the one batch; the batch answer is the new one, not the old hash
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM stage_model_result WHERE book_id = ? AND stage = 'TOC_PARSE'", Integer.class, id))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT input_hash FROM stage_model_result WHERE book_id = ? AND purpose = 'TOC_PARSE:29-30'""",
                String.class, id)).isNotEqualTo("other");
    }

    @Test
    void ownerPagesAreParsedWithoutAskingTheModelWhereTheyAre() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("parse-user-" + System.nanoTime(), true), "\"tocPages\":\"29-30\"");
        engine.runUntilIdle();

        assertThat(stageSummary(id, "TOC_PARSE")).contains("12 entries");
        assertThat(calls(id, "TOC_PAGE")).isZero();
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(1);
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.TOC);
    }

    @Test
    void aBookWithoutContentsSkipsTheParseAndGetsSyntheticSections() throws Exception {
        UUID id = upload(TestBooks.numbered("parse-none-" + System.nanoTime(), 45, 0));
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("SKIPPED");
        assertThat(calls(id, "TOC_PARSE")).isZero();
        SectionTree tree = tree(id);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.SYNTHETIC);
        assertThat(titles(tree)).containsExactly("Pages 1–20", "Pages 21–40", "Pages 41–45");
        assertThat(tree.sections().get(2).pdfPageEnd()).isEqualTo(45);
        assertThat(calls(id, "SECTION_KIND")).isZero();
    }
}
