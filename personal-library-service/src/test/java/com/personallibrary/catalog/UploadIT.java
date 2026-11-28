package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.MessageDigest;
import java.util.HexFormat;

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
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class UploadIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void uploadStoresLargeObjectWithMatchingHashAndSizeAndIsListed() throws Exception {
        byte[] pdf = TestPdfFactory.pdf(7, "upload-it");
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        int before = largeObjects();

        MvcResult created = mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "C:\\fakepath\\Clean Architecture.pdf",
                                "application/pdf", pdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.originalFilename").value("Clean Architecture.pdf"))
                .andExpect(jsonPath("$.pageCount").value(7))
                .andExpect(jsonPath("$.sizeBytes").value(pdf.length))
                .andExpect(jsonPath("$.sha256").value(sha256))
                .andExpect(jsonPath("$.indexingStatus").value("PENDING"))
                .andReturn();
        String id = json.readTree(created.getResponse().getContentAsString()).get("id").asText();

        assertThat(largeObjects()).isEqualTo(before + 1);
        assertThat(jdbc.sql("SELECT version = 1 AND created_at IS NOT NULL AND updated_at >= created_at FROM book WHERE id = ?")
                .param(java.util.UUID.fromString(id)).query(Boolean.class).single()).isTrue();
        assertThat(created.getResponse().getHeader("Location")).isEqualTo("/api/books/" + id);

        mvc.perform(get("/api/books/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.sha256").value(sha256));

        String list = mvc.perform(get("/api/books")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        JsonNode books = json.readTree(list);
        assertThat(books.findValuesAsString("id")).contains(id);

        // The row of pdf_blob points at a real large object of the same size.
        long storedSize = jdbc.sql("""
                SELECT (SELECT sum(length(data)) FROM pg_largeobject WHERE loid = b.oid)
                FROM pdf_blob b WHERE b.sha256 = ?""").param(sha256).query(Long.class).single();
        assertThat(storedSize).isEqualTo(pdf.length);
    }

    @Test
    void unknownBookIsProblemJson() throws Exception {
        mvc.perform(get("/api/books/00000000-0000-7000-8000-000000000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
        mvc.perform(get("/api/books/00000000-0000-7000-8000-000000000000/file"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void missingFilePartIsBadRequest() throws Exception {
        mvc.perform(multipart("/api/books"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UPLOAD_MISSING_FILE"));
    }

    @Test
    void eachRejectionHasItsCode() throws Exception {
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "a.txt", "text/plain",
                        "hello".getBytes())))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UPLOAD_NOT_PDF"));
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "fake.pdf", "application/pdf",
                        "PK-not-a-pdf".getBytes())))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UPLOAD_NOT_PDF"));
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "empty.pdf", "application/pdf",
                        TestPdfFactory.pdf(0, "zero-pages"))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.detail").value("The PDF has no pages"));
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "big.pdf", "application/pdf",
                        TestPdfFactory.pdf(2001, "too-many"))))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UPLOAD_TOO_MANY_PAGES"));
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "locked.pdf", "application/pdf",
                        TestPdfFactory.encrypted("secret", "owner", "locked"))))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UPLOAD_ENCRYPTED"));
    }

    @Test
    void ownerPasswordOnlyPdfIsAccepted() throws Exception {
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "restricted.pdf",
                        "application/pdf", TestPdfFactory.encrypted("", "owner", "restricted-it"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.pageCount").value(1));
    }

    private int largeObjects() {
        return jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single();
    }
}
