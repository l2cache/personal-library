package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

/** A contents too long for one answer is read in batches that fit the output limit of the model. */
class LongContentsIT extends AbstractSectionIT {

    @Test
    void aThousandEntriesAreParsedInBatchesUnderAnOutputLimit() throws Exception {
        // an answer longer than 5000 characters is cut off, as a vendor does at its limit: three pages fit
        controls.outputCharacters = 5000;
        UUID id = upload(TocBooks.longContents("long-" + System.nanoTime(), 1000, 30), "\"tocPages\":\"2-35\"");
        engine.runUntilIdle();

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageSummary(id, "TOC_PARSE")).startsWith("1000 entries in 1 level from PDF pages 2-35");
        assertThat(jdbc.queryForObject("""
                SELECT jsonb_array_length(result -> 'entries') FROM stage_model_result
                WHERE book_id = ? AND stage = 'TOC_PARSE' AND purpose = 'TOC_PARSE'""", Integer.class, id))
                .isEqualTo(1000);
        // no entry twice, none lost
        assertThat(jdbc.queryForObject("""
                SELECT count(DISTINCT e ->> 'title') FROM stage_model_result, jsonb_array_elements(result -> 'entries') e
                WHERE book_id = ? AND stage = 'TOC_PARSE' AND purpose = 'TOC_PARSE'""", Integer.class, id))
                .isEqualTo(1000);
        // batches that were cut off were split, not given up
        int ok = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = 'TOC_PARSE' "
                + "AND status = 'SUCCEEDED'", Integer.class, id);
        int cutOff = calls(id, "TOC_PARSE") - ok;
        assertThat(cutOff).isGreaterThan(0);
        assertThat(ok).isGreaterThan(10);
        assertThat(stageStatus(id, "SECTION_MAP")).isEqualTo("DONE");

        // a second run answers every batch from the stored result
        int before = calls(id, "TOC_PARSE");
        runAgain(id, "TOC_PARSE");
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(before);
    }

    @Test
    void anAnswerThatIsInvalidForAnyOtherReasonIsAskedOnceMoreAndNotSplit() throws Exception {
        controls.invalidTocParse = true;
        UUID id = upload(TocBooks.contentsAtBack("invalid-" + System.nanoTime(), true));
        engine.runUntilIdle();

        // one batch: asked twice, never split into halves; the stage fails and waits for its retry
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stage_model_result WHERE book_id = ? "
                + "AND purpose LIKE 'TOC_PARSE:%'", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = 'TOC_PARSE'",
                String.class, id)).contains("invalid twice").contains("finish reason stop");
    }

    @Test
    void aRunStopsAtItsLimitOfCallsAndSaysSo() throws Exception {
        controls.outputCharacters = 10; // every answer is cut off, however small the batch
        UUID id = upload(TocBooks.longContents("capped-" + System.nanoTime(), 600, 30), "\"tocPages\":\"2-21\"");
        engine.runUntilIdle();

        int limit = TocParser.maxCalls(20);
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(limit);
        assertThat(jdbc.queryForObject("SELECT error FROM processing_job WHERE book_id = ? AND stage = 'TOC_PARSE'",
                String.class, id)).contains("the limit of " + limit + " model calls");
    }
}
