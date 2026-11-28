package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.personallibrary.TestPdfFactory;

import org.junit.jupiter.api.Test;

class NoTextLayerIT extends AbstractPipelineIT {

    @Test
    void aScanIsFlaggedWithoutAModel() throws Exception {
        UUID id = upload(TestPdfFactory.scanned("scan-" + System.nanoTime(), "A Scanned Title", "Some Author"));
        long calls = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Long.class, id);

        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT has_text_layer FROM book_text WHERE book_id = ?", Boolean.class, id))
                .isFalse();
        assertThat(indexingStatus(id)).isEqualTo("NO_TEXT_LAYER");
        assertThat(jobStatuses(id).get("EXTRACT_TEXT")).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Long.class, id))
                .isEqualTo(calls);
        mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("NO_TEXT_LAYER"))
                .andExpect(jsonPath("$.stages[?(@.stage=='EXTRACT_TEXT')].summary").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.containsString("No text layer"))));
    }

    @Test
    void aScanWithTypesetFrontAndBackMatterIsStillFlagged() {
        int pages = 200;
        int bodyPages = 0;
        int bodyTextPages = 0;
        for (int page = 1; page <= pages; page++) {
            boolean hasText = page <= ExtractTextStage.MATTER_PAGES || page > pages - ExtractTextStage.MATTER_PAGES;
            if (ExtractTextStage.isBody(page, pages)) {
                bodyPages++;
                bodyTextPages += hasText ? 1 : 0;
            }
        }

        assertThat(bodyPages).isEqualTo(pages - 2 * ExtractTextStage.MATTER_PAGES);
        assertThat(bodyTextPages).isZero();
        assertThat(ExtractTextStage.hasTextLayer(bodyTextPages, bodyPages)).isFalse();
        // a short book has no separate matter: every page counts
        assertThat(ExtractTextStage.isBody(1, ExtractTextStage.MIN_BODY_BOOK_PAGES)).isTrue();
    }

    @Test
    void theRuleNeedsTextOnAtLeastFivePercentOfTheBodyPages() {
        assertThat(ExtractTextStage.hasTextLayer(0, 100)).isFalse();
        assertThat(ExtractTextStage.hasTextLayer(4, 100)).isFalse();
        assertThat(ExtractTextStage.hasTextLayer(5, 100)).isTrue();
        assertThat(ExtractTextStage.hasTextLayer(1, 1)).isTrue();
        assertThat(ExtractTextStage.hasTextLayer(0, 1)).isFalse();
    }
}
