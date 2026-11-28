package com.personallibrary.catalog;

import static com.personallibrary.UploadRequests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A vendor that fails does not fail the upload: the book is stored, catalog-ready with its local identification and
 * the state FALLBACK; retrying identifies it without touching what the owner set.
 */
@AutoConfigureMockMvc
class IdentificationFallbackIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;
    @MockitoSpyBean
    IdentifyBookStubResponder responder;

    @AfterEach
    void vendorWorksAgain() {
        doCallRealMethod().when(responder).respond(any());
    }

    private void vendorFails() {
        doThrow(new IllegalStateException("vendor is down")).when(responder).respond(any());
    }

    private JsonNode upload(String filename, byte[] pdf, String metadataJson) throws Exception {
        var request = multipart("/api/books").file(new MockMultipartFile("file", filename, "application/pdf", pdf));
        if (metadataJson != null) {
            request.file(metadata(metadataJson));
        }
        return json.readTree(mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void aFailingVendorStillCreatesTheBookWithTheBestLocalIdentification() throws Exception {
        vendorFails();
        byte[] pdf = TestPdfFactory.withText("fallback-" + System.nanoTime(), "Properties Title", "Props Author",
                "some text");

        JsonNode book = upload("Fallback Book.pdf", pdf, null);

        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");
        assertThat(book.get("identificationFailure").asText()).isNotBlank();
        assertThat(book.get("catalogReadyAt").isNull()).isFalse();
        assertThat(book.get("title").asText()).isEqualTo("Properties Title");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("PDF_METADATA");
        assertThat(book.get("authors").get(0).get("name").asText()).isEqualTo("Props Author");
        UUID id = UUID.fromString(book.get("id").asText());

        // The PDF is stored and the failed call is in the log, referenced by the book.
        assertThat(jdbc.sql("SELECT count(*) FROM pdf_blob b JOIN book k ON k.pdf_blob_id = b.id WHERE k.id = :id")
                .param("id", id).query(Integer.class).single()).isEqualTo(1);
        Map<String, Object> call = jdbc.sql("SELECT id, status FROM llm_call WHERE book_id = :id")
                .param("id", id).query().singleRow();
        assertThat(call).containsEntry("status", "ERROR");
        assertThat(book.get("identificationCallId").asText()).isEqualTo(call.get("id").toString());

        // It is listed, flagged as a fallback, and its file can be read.
        JsonNode items = json.readTree(mvc.perform(get("/api/books?limit=200")).andReturn().getResponse()
                .getContentAsString()).get("items");
        boolean listed = false;
        for (JsonNode item : items) {
            if (item.get("id").asText().equals(id.toString())) {
                listed = true;
                assertThat(item.get("identificationState").asText()).isEqualTo("FALLBACK");
            }
        }
        assertThat(listed).isTrue();
        mvc.perform(get("/api/books/" + id + "/file")).andExpect(status().isOk());
    }

    @Test
    void withoutAnyLocalValuesTheFileNameBecomesTheTitle() throws Exception {
        vendorFails();

        JsonNode book = upload("Only A File Name.pdf", TestPdfFactory.withPageSize("plain-" + System.nanoTime(), 200, 200), null);

        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");
        assertThat(book.get("title").asText()).isEqualTo("Only A File Name");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("FILENAME");
        assertThat(book.get("authors")).isEmpty();
    }

    @Test
    void retryIdentifiesTheBookButKeepsWhatTheOwnerSet() throws Exception {
        vendorFails();
        JsonNode book = upload("Retry Me.pdf", TestPdfFactory.pdf(2, "retry-" + System.nanoTime()), null);
        String id = book.get("id").asText();
        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");

        // The owner corrects the title while the book is in the fallback state.
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\": \"Owner Title\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sources.TITLE").value("USER"));

        doCallRealMethod().when(responder).respond(any());
        mvc.perform(post("/api/books/" + id + "/identification"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.identificationState").value("IDENTIFIED"))
                .andExpect(jsonPath("$.identificationFailure").doesNotExist())
                .andExpect(jsonPath("$.title").value("Owner Title"))
                .andExpect(jsonPath("$.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.authors[0].name").value("Stub Author"))
                .andExpect(jsonPath("$.sources.AUTHORS").value("MODEL"))
                .andExpect(jsonPath("$.publisher").value("Stub Press"))
                .andExpect(jsonPath("$.sources.PUBLISHER").value("MODEL"));

        // Identified books are not retried again, and the grid shows the new state.
        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOK_IDENTIFICATION_NOT_RETRYABLE"));
        assertThat(jdbc.sql("SELECT identification_state FROM book_card WHERE book_id = :id")
                .param("id", UUID.fromString(id)).query(String.class).single()).isEqualTo("IDENTIFIED");
        assertThat(jdbc.sql("SELECT title FROM book_card WHERE book_id = :id").param("id", UUID.fromString(id))
                .query(String.class).single()).isEqualTo("Owner Title");
    }

    @Test
    void retryOfAnUnknownBookIsNotFound() throws Exception {
        mvc.perform(post("/api/books/00000000-0000-7000-8000-000000000000/identification"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }
}
