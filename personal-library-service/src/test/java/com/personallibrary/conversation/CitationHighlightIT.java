package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.UploadRequests;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The rectangles of a citation: computed from the real PDF when the answer completes, kept in PostgreSQL, found again
 * through the anchor when the book's text was extracted again, and stated as not located when the span is gone.
 */
class CitationHighlightIT extends AbstractHighlightBookIT {

    @Test
    void theRectanglesAreComputedAndStoredWhenTheAnswerCompletes() throws Exception {
        Citation made = cite();

        // the whole sentence, over the line breaks and the page break
        assertThat(made.excerpt()).isEqualTo("The aggregate root guards the consistency boundary of the aggregate and keeps "
                + "every invariant true while the sentence continues here on the next page.");
        assertThat(made.pdfPage()).isEqualTo(1);
        assertThat(made.pdfPageEnd()).isEqualTo(2);
        CitationHighlight highlight = made.highlight();
        assertThat(highlight).isNotNull();
        assertThat(highlight.status()).isEqualTo(CitationHighlight.Status.LOCATED);
        assertThat(highlight.pages()).extracting(com.personallibrary.processing.HighlightService.HighlightPage::page).containsExactly(1, 2);
        assertThat(highlight.pages().get(0).rects()).hasSize(2); // two lines on the first page
        assertThat(highlight.pages().get(1).rects()).hasSize(1); // the first line of the second page only
        for (var page : highlight.pages()) {
            for (var rect : page.rects()) {
                assertThat(rect.x()).isBetween(0.0, 1.0);
                assertThat(rect.y()).isBetween(0.0, 1.0);
                assertThat(rect.x() + rect.width()).isBetween(0.0, 1.0);
                assertThat(rect.y() + rect.height()).isBetween(0.0, 1.0);
            }
        }
        // 72 pt from the left of a 612 pt page; the first line is near the top (700 of 792 pt from the bottom)
        var first = highlight.pages().get(0).rects().get(0);
        assertThat(first.x()).isCloseTo(72.0 / 612, org.assertj.core.data.Offset.offset(0.005));
        assertThat(first.y()).isBetween(0.10, 0.13);
        // stored: reading the citation again does not need the PDF
        assertThat(stored(made.id())).contains("LOCATED");
        JsonNode read = read(made.id());
        assertThat(read.get("highlight").get("status").asText()).isEqualTo("LOCATED");
        assertThat(read.get("highlight").get("pages").get(1).get("page").asInt()).isEqualTo(2);
        assertThat(read.toString()).doesNotContain("\"anchor\"");
    }

    @Test
    void whenTheTextWasExtractedAgainTheSpanIsFoundThroughTheAnchor() throws Exception {
        Citation made = cite();
        jdbc.update("UPDATE citation SET highlight = NULL WHERE id = ?", made.id());
        // generation 2: the same words with another layout (no line breaks inside the sentence)
        String first = page1.replace('\n', ' ');
        long generation = 20 + System.nanoTime() % 1000;
        insertPages(generation, first, page2);
        jdbc.update("UPDATE book_text SET generation = ? WHERE book_id = ?", generation, book);
        try {
            JsonNode read = read(made.id());

            JsonNode highlight = read.get("highlight");
            assertThat(highlight.get("status").asText()).isEqualTo("RELOCATED");
            assertThat(highlight.get("textGeneration").asLong()).isEqualTo(generation);
            assertThat(highlight.get("pages")).hasSize(2);
            assertThat(highlight.get("pages").get(0).get("rects")).hasSize(2);
            // the snapshot of the citation itself is untouched
            assertThat(read.get("textGeneration").asLong()).isEqualTo(1);
        } finally {
            jdbc.update("UPDATE book_text SET generation = 1 WHERE book_id = ?", book);
        }
    }

    @Test
    void aSpanThatIsGoneIsSaidNotToBeLocatedAndLookedForAgainWhenTheTextChanges() throws Exception {
        Citation made = cite();
        jdbc.update("UPDATE citation SET highlight = NULL WHERE id = ?", made.id());
        long gone = 5000 + System.nanoTime() % 1000;
        insertPages(gone, "Entirely different words about gardens and quokkas.", "Nothing of the old passage is left.");
        jdbc.update("UPDATE book_text SET generation = ? WHERE book_id = ?", gone, book);
        try {
            JsonNode highlight = read(made.id()).get("highlight");
            assertThat(highlight.get("status").asText()).isEqualTo("NOT_LOCATED");
            assertThat(highlight.get("pages")).isEmpty();
            assertThat(highlight.get("checkedGeneration").asLong()).isEqualTo(gone);
            // the page is still the citation's own
            assertThat(read(made.id()).get("pdfPage").asInt()).isEqualTo(1);
        } finally {
            jdbc.update("UPDATE book_text SET generation = 1 WHERE book_id = ?", book);
        }
        // the text is the old one again: the span is looked for again
        assertThat(read(made.id()).get("highlight").get("status").asText()).isEqualTo("LOCATED");
    }

    @Test
    void aPassageOfTheSearchPageIsHighlightedOnDemand() throws Exception {
        int end = (page1 + "\n" + page2).codePointCount(0, (page1 + "\n" + page2).length());
        JsonNode located = fixture.library.get("/api/books/" + book + "/highlight?generation=1&start=0&end=" + end);
        assertThat(located.get("status").asText()).isEqualTo("LOCATED");
        assertThat(located.get("pages")).hasSize(2);
        assertThat(located.get("pages").get(0).get("rects")).hasSize(2);

        JsonNode changed = fixture.library.get("/api/books/" + book + "/highlight?generation=99&start=0&end=10");
        assertThat(changed.get("status").asText()).isEqualTo("TEXT_CHANGED");
        assertThat(changed.get("pages")).isEmpty();
        mvc.perform(get("/api/books/" + UUID.randomUUID() + "/highlight?generation=1&start=0&end=10"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aPdfThatCannotBeParsedGivesA200WithAStoredReasonAndIsNotParsedAgainOnEveryRead() throws Exception {
        Citation made = cite();
        jdbc.update("UPDATE citation SET highlight = NULL WHERE id = ?", made.id());
        UUID blob = jdbc.queryForObject("SELECT pdf_blob_id FROM book WHERE id = ?", UUID.class, book);
        Path cached = CACHE_DIR.resolve("pdf").resolve(blob + ".pdf");
        Files.createDirectories(cached.getParent());
        byte[] good = Files.exists(cached) ? Files.readAllBytes(cached) : null;
        Files.writeString(cached, "this is not a pdf at all");
        try {
            JsonNode first = read(made.id()).get("highlight");

            assertThat(first.get("status").asText()).isEqualTo("NOT_LOCATED");
            assertThat(first.get("reason").asText()).isEqualTo("PDF_UNREADABLE");
            String computedAt = first.get("computedAt").asText();
            // not parsed again at once: the stored result is returned as it is
            assertThat(read(made.id()).get("highlight").get("computedAt").asText()).isEqualTo(computedAt);
        } finally {
            if (good != null) {
                Files.write(cached, good);
            } else {
                Files.deleteIfExists(cached);
            }
        }
        // an hour later (here: made old) it is tried again, and the PDF is fine now
        jdbc.update("UPDATE citation SET highlight = jsonb_set(highlight, '{computedAt}', to_jsonb(?::text)) WHERE id = ?",
                java.time.Instant.now().minusSeconds(7200).toString(), made.id());
        assertThat(read(made.id()).get("highlight").get("status").asText()).isEqualTo("LOCATED");
    }

    @Test
    void aLateWriterDoesNotOverwriteANewerResult() throws Exception {
        Citation made = cite();
        var newer = made.highlight();
        var older = new CitationHighlight(CitationHighlight.Status.NOT_LOCATED, null, null, null, List.of(), 1L, false,
                "NOT_FOUND", com.personallibrary.processing.HighlightService.ALGORITHM_VERSION,
                newer.computedAt().minusSeconds(60));

        assertThat(store.updateHighlight(made.id(), older, null)).isFalse();

        assertThat(read(made.id()).get("highlight").get("status").asText()).isEqualTo("LOCATED");
    }

    @Test
    void theHighlightEndpointBoundsItsRange() throws Exception {
        String base = "/api/books/" + book + "/highlight?generation=1";

        mvc.perform(get(base + "&start=-1&end=10")).andExpect(status().isBadRequest());
        mvc.perform(get(base + "&start=10&end=10")).andExpect(status().isBadRequest());
        mvc.perform(get(base + "&start=20&end=10")).andExpect(status().isBadRequest());
        mvc.perform(get(base + "&start=0&end=1000000")).andExpect(status().isBadRequest());
        assertThat(fixture.library.get(base + "&start=0&end=10").get("partial").asBoolean()).isFalse();
    }

    @Test
    void anUnexpectedFailureWhileComputingStillAnswersTheReadWithTheCitation() throws Exception {
        Citation made = cite();
        // an anchor the service cannot read: the computation fails with a RuntimeException
        jdbc.update("UPDATE citation SET highlight = NULL, anchor = '\"not an object\"'::jsonb WHERE id = ?", made.id());

        JsonNode read = read(made.id());

        assertThat(read.get("id").asText()).isEqualTo(made.id().toString());
        assertThat(read.has("highlight") && !read.get("highlight").isNull()).isFalse();
    }
}
