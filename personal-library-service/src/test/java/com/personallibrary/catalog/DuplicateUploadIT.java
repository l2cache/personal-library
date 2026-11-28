package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class DuplicateUploadIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void sameContentUnderAnotherNameIsRejectedWithLinkToTheExistingBook() throws Exception {
        byte[] pdf = TestPdfFactory.pdf(3, "duplicate-it");
        String body = mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "first.pdf", "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String firstId = json.readTree(body).get("id").asText();
        int objects = largeObjects();
        int books = count("book");

        mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "renamed copy.pdf", "application/pdf", pdf)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("UPLOAD_DUPLICATE"))
                .andExpect(jsonPath("$.existingBookId").value(firstId));

        assertThat(largeObjects()).as("the rejected copy leaves no large object").isEqualTo(objects);
        assertThat(count("book")).isEqualTo(books);
    }

    private int largeObjects() {
        return jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single();
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }
}
