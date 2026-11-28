package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class CoverBackfillIT extends AbstractPipelineIT {

    @Test
    void aBookWithoutCoverGetsOneFromThePipeline() throws Exception {
        UUID id = upload(TestBooks.numbered("cover-" + System.nanoTime(), 4, 0));
        // a book catalogued before covers existed
        jdbc.update("DELETE FROM book_image WHERE book_id = ?", id);
        jdbc.update("UPDATE book_card SET has_cover = false WHERE book_id = ?", id);
        mvc.perform(get("/api/books/" + id + "/cover")).andExpect(status().isNotFound());

        engine.runUntilIdle();

        mvc.perform(get("/api/books/" + id + "/cover")).andExpect(status().isOk());
        mvc.perform(get("/api/books/" + id + "/cover?size=thumb")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT has_cover FROM book_card WHERE book_id = ?", Boolean.class, id))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT summary FROM processing_job WHERE book_id = ? AND stage = 'COVER'",
                String.class, id)).contains("rendered");
    }

    @Test
    void aBookWithACoverIsLeftAlone() throws Exception {
        UUID id = upload(TestBooks.numbered("cover-kept-" + System.nanoTime(), 4, 0));
        UUID coverId = jdbc.queryForObject("SELECT id FROM book_image WHERE book_id = ? AND kind = 'COVER'",
                UUID.class, id);

        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT id FROM book_image WHERE book_id = ? AND kind = 'COVER'", UUID.class,
                id)).isEqualTo(coverId);
        assertThat(jdbc.queryForObject("SELECT summary FROM processing_job WHERE book_id = ? AND stage = 'COVER'",
                String.class, id)).contains("already present");
    }
}
