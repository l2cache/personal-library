package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class PipelineRunsLocalStagesIT extends AbstractPipelineIT {

    @Test
    void uploadQueuesTheStagesAndTheEngineStoresTheText() throws Exception {
        UUID id = upload(TestBooks.numbered("pipeline-" + System.nanoTime(), 14, 2));
        assertThat(indexingStatus(id)).isEqualTo("PENDING");

        engine.runUntilIdle();

        assertThat(jobStatuses(id)).containsEntry("COVER", "DONE").containsEntry("EXTRACT_TEXT", "DONE")
                .containsEntry("PAGE_LABELS", "DONE").containsEntry("TOC_LOCATE", "DONE");
        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_page_active WHERE book_id = ?", Integer.class, id))
                .isEqualTo(14);
        assertThat(jdbc.queryForObject("SELECT text FROM book_page_active WHERE book_id = ? AND page_no = 3", String.class,
                id)).contains("Marker 3 ends here");
        assertThat(jdbc.queryForObject("SELECT extractor_version FROM book_text WHERE book_id = ?", String.class, id))
                .isEqualTo(PdfTextExtractor.EXTRACTOR_VERSION);
        // the grid card follows the status
        assertThat(jdbc.queryForObject("SELECT status FROM book_card WHERE book_id = ?", String.class, id))
                .isEqualTo("READY");
    }

    @Test
    void charOffsetsAreGlobalAndJoinPagesWithOneNewline() throws Exception {
        UUID id = upload(TestBooks.numbered("offsets-" + System.nanoTime(), 6, 0));
        engine.runUntilIdle();

        var rows = jdbc.queryForList("SELECT page_no, text, char_start, char_end FROM book_page_active WHERE book_id = ? "
                + "ORDER BY page_no", id);
        long expectedStart = 0;
        for (var row : rows) {
            String text = (String) row.get("text");
            assertThat(((Number) row.get("char_start")).longValue()).isEqualTo(expectedStart);
            long length = text.codePointCount(0, text.length());
            assertThat(((Number) row.get("char_end")).longValue()).isEqualTo(expectedStart + length);
            expectedStart += length + 1;
        }
    }

    /**
     * Offsets count code points, like PostgreSQL's substr/char_length: slicing the joined text in SQL and in Java at the
     * stored offsets gives the page, also when a page holds characters outside the BMP.
     */
    @Test
    void offsetsSliceTheJoinedTextInSqlAndInJavaAlikeForAstralCharacters() throws Exception {
        String astral = "x" + new String(Character.toChars(0x1F600)) + new String(Character.toChars(0x1D538)) + "y";
        UUID id = upload(TestBooks.numbered("astral-" + System.nanoTime(), 3, 0));
        engine.runUntilIdle();
        // the generated PDF has no astral glyph, so store one the way an extracted page would hold it
        long generation = jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id);
        jdbc.update("UPDATE book_page SET text = ? WHERE book_id = ? AND generation = ? AND page_no = 2", astral, id,
                generation);
        jdbc.update("""
                UPDATE book_page p SET char_start = s.start, char_end = s.start + char_length(p.text)
                FROM (SELECT page_no, sum(char_length(text) + 1) OVER (ORDER BY page_no) - char_length(text) - 1 AS start
                      FROM book_page WHERE book_id = ? AND generation = ?) s
                WHERE p.book_id = ? AND p.generation = ? AND p.page_no = s.page_no""", id, generation, id, generation);

        var rows = jdbc.queryForList("SELECT text, char_start, char_end FROM book_page_active WHERE book_id = ? "
                + "ORDER BY page_no", id);
        String joined = String.join("\n", rows.stream().map(r -> (String) r.get("text")).toList());
        for (var row : rows) {
            int start = joined.offsetByCodePoints(0, ((Number) row.get("char_start")).intValue());
            int end = joined.offsetByCodePoints(0, ((Number) row.get("char_end")).intValue());
            assertThat(joined.substring(start, end)).isEqualTo(row.get("text"));
        }
        long start = ((Number) rows.get(1).get("char_start")).longValue();
        long length = ((Number) rows.get(1).get("char_end")).longValue() - start;
        assertThat(jdbc.queryForObject("SELECT substr(?::text, ?::int, ?::int)", String.class, joined, start + 1, length))
                .isEqualTo(astral);
        assertThat(astral.length()).isEqualTo(6);
        assertThat(length).isEqualTo(4);
    }

    @Test
    void inferredPrintedLabelsAreServedByThePagesEndpoint() throws Exception {
        UUID id = upload(TestBooks.numbered("inferred-" + System.nanoTime(), 14, 2));
        // before the pipeline ran the endpoint reads the PDF, which declares no labels
        mvc.perform(get("/api/books/" + id + "/pages")).andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("NONE"));

        engine.runUntilIdle();

        mvc.perform(get("/api/books/" + id + "/pages")).andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("HEADER_FOOTER"))
                .andExpect(jsonPath("$.labels.length()").value(14))
                .andExpect(jsonPath("$.labels[0]").doesNotExist())
                .andExpect(jsonPath("$.labels[1]").doesNotExist())
                .andExpect(jsonPath("$.labels[2]").value("1"))
                .andExpect(jsonPath("$.labels[13]").value("12"));
    }

    @Test
    void pdfPageLabelsAreStoredAsTheirOwnSource() throws Exception {
        UUID id = upload(com.personallibrary.TestPdfFactory.withRomanThenArabicLabels(3, 4,
                "own-labels-" + System.nanoTime()));
        engine.runUntilIdle();

        assertThat(labels(id)).containsExactly("i", "ii", "iii", "1", "2", "3", "4");
        mvc.perform(get("/api/books/" + id + "/pages")).andExpect(jsonPath("$.source").value("PDF_PAGE_LABELS"));
    }

    @Test
    void processingEndpointListsTheStagesInPipelineOrder() throws Exception {
        UUID id = upload(TestBooks.numbered("endpoint-" + System.nanoTime(), 8, 0));

        mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("PENDING"))
                .andExpect(jsonPath("$.stages.length()").value(registry.order().size()))
                .andExpect(jsonPath("$.stages[0].status").value("PENDING"));

        engine.runUntilIdle();

        mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("READY"))
                .andExpect(jsonPath("$.indexingMode").value("SYNC"))
                .andExpect(jsonPath("$.stages[?(@.stage=='EXTRACT_TEXT')].status").value("DONE"))
                .andExpect(jsonPath("$.stages[?(@.stage=='EXTRACT_TEXT')].summary").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.containsString("8 pages"))))
                .andExpect(jsonPath("$.stages[?(@.stage=='PAGE_LABELS')].after[0]").value("EXTRACT_TEXT"));
    }

    @Test
    void processingOfAnUnknownBookIs404() throws Exception {
        mvc.perform(get("/api/books/" + UUID.randomUUID() + "/processing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }
}
