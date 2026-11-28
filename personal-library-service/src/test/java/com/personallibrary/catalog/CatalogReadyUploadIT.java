package com.personallibrary.catalog;

import static com.personallibrary.UploadRequests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/** An upload returns a book that is already catalog-ready: cover, identification and readiness. */
@AutoConfigureMockMvc
class CatalogReadyUploadIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void uploadReturnsCoverAndStubIdentifiedMetadataAndLogsTheIdentificationCall() throws Exception {
        byte[] pdf = TestPdfFactory.withText("catalog-ready-" + System.nanoTime(), null, null,
                "Domain-Driven Design", "Chapter one");

        String body = mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "Domain Driven Design.pdf", "application/pdf", pdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Domain Driven Design"))
                .andExpect(jsonPath("$.authors[0].name").value("Stub Author"))
                .andExpect(jsonPath("$.language").value("en"))
                .andExpect(jsonPath("$.publicationYear").value(2020))
                .andExpect(jsonPath("$.sources.TITLE").value("MODEL"))
                .andExpect(jsonPath("$.sources.AUTHORS").value("MODEL"))
                .andExpect(jsonPath("$.hasCover").value(true))
                .andExpect(jsonPath("$.catalogReadyAt").isNotEmpty())
                .andExpect(jsonPath("$.indexingStatus").value("PENDING"))
                .andExpect(jsonPath("$.indexingMode").value("SYNC"))
                .andExpect(jsonPath("$.identificationState").value("IDENTIFIED"))
                .andExpect(jsonPath("$.identificationFailure").doesNotExist())
                .andExpect(jsonPath("$.identificationCallId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());

        // The identification call is in the call log, tied to the book.
        List<Map<String, Object>> calls = jdbc.sql("""
                SELECT purpose, role, status, prompt_id FROM llm_call WHERE book_id = :id""")
                .param("id", id).query().listOfRows();
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0)).containsEntry("purpose", "IDENTIFY_BOOK")
                .containsEntry("prompt_id", "catalog/identify-book").containsEntry("status", "SUCCEEDED");

        // Both cover images are stored in PostgreSQL.
        assertThat(jdbc.sql("SELECT count(*) FROM book_image WHERE book_id = :id AND length(bytes) > 0")
                .param("id", id).query(Integer.class).single()).isEqualTo(2);

        // The grid lists it with title and authors.
        JsonNode cards = json.readTree(mvc.perform(get("/api/books")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).get("items");
        JsonNode card = null;
        for (JsonNode c : cards) {
            if (c.get("id").asText().equals(id.toString())) {
                card = c;
            }
        }
        assertThat(card).isNotNull();
        assertThat(card.get("title").asText()).isEqualTo("Domain Driven Design");
        assertThat(card.get("authors").get(0).asText()).isEqualTo("Stub Author");
        assertThat(card.get("hasCover").asBoolean()).isTrue();
    }

    @Test
    void pdfPropertiesAreUsedAsHintsAndAuthorsAreSharedBetweenBooks() throws Exception {
        String author = "Shared Writer " + System.nanoTime();
        byte[] first = TestPdfFactory.withText("shared-1-" + System.nanoTime(), "T1", author, "one");
        byte[] second = TestPdfFactory.withText("shared-2-" + System.nanoTime(), "T2", author, "two");
        for (byte[] pdf : List.of(first, second)) {
            mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "x.pdf", "application/pdf", pdf))
                            .file(metadata(json.writeValueAsString(Map.of("title", "Given Title", "authors",
                                    List.of(author))))))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.authors[0].name").value(author));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM author WHERE normalized_name = :n")
                .param("n", author.toLowerCase()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aBookWithoutTextLayerIsStillCatalogued() throws Exception {
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "Scanned Notes.pdf",
                        "application/pdf", TestPdfFactory.pdf(3, "no-text-" + System.nanoTime()))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Scanned Notes"))
                .andExpect(jsonPath("$.hasCover").value(true));
    }
}
