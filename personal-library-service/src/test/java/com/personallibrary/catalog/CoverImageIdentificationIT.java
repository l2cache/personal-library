package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

/** A PDF without a text layer is identified from its rendered first page; a PDF with text is not sent an image. */
@AutoConfigureMockMvc
class CoverImageIdentificationIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    private UUID upload(String filename, byte[] pdf) throws Exception {
        JsonNode book = json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file",
                        filename, "application/pdf", pdf))).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString());
        return UUID.fromString(book.get("id").asText());
    }

    private Map<String, Object> call(UUID book) {
        return jdbc.sql("SELECT request::text AS request, request -> 'attachments' -> 0 ->> 'sha256' AS sha,"
                + " response_text FROM llm_call WHERE book_id = :id").param("id", book).query().singleRow();
    }

    @Test
    void anImageOnlyPdfSendsItsCoverAndTheLogHoldsOnlyADescription() throws Exception {
        UUID id = upload("scan0042.pdf", TestPdfFactory.scanned("scan-" + System.nanoTime(), "THE SCANNED BOOK",
                "A. Writer"));

        Map<String, Object> call = call(id);
        String request = (String) call.get("request");
        assertThat(request).contains("\"attachments\"").contains("image/png").contains("book:" + id + "/COVER");
        // The attachment is exactly the stored cover, recognised by its hash; no bytes are logged.
        byte[] cover = jdbc.sql("SELECT bytes FROM book_image WHERE book_id = :id AND kind = 'COVER'")
                .param("id", id).query(byte[].class).single();
        assertThat(call.get("sha")).isEqualTo(sha256(cover));
        assertThat(request).doesNotContain("iVBORw0KGgo");
        assertThat((String) call.get("response_text")).contains("cover image");
    }

    @Test
    void aPdfWithTextIsNotSentAnImage() throws Exception {
        UUID id = upload("text.pdf", TestPdfFactory.withText("text-" + System.nanoTime(), null, null, "Has text"));

        assertThat((String) call(id).get("request")).doesNotContain("attachments");
    }

    private static String sha256(byte[] data) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
