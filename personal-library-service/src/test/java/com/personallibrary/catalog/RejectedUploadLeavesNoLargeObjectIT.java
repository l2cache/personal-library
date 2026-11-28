package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Rejections that happen after the bytes were streamed into a large object (page limit, password, broken structure)
 * must roll the object back.
 */
@AutoConfigureMockMvc
class RejectedUploadLeavesNoLargeObjectIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;

    @Test
    void rejectedUploadsLeaveTheLargeObjectCountUnchanged() throws Exception {
        int objects = largeObjects();
        int blobs = count("pdf_blob");

        Stream.of(
                        TestPdfFactory.pdf(2001, "rollback-pages"),
                        TestPdfFactory.encrypted("secret", "owner", "rollback-encrypted"),
                        "%PDF-1.4\nheader only, no structure".getBytes())
                .forEach(content -> {
                    try {
                        mvc.perform(multipart("/api/books")
                                        .file(new MockMultipartFile("file", "x.pdf", "application/pdf", content)))
                                .andExpect(status().is4xxClientError());
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });

        assertThat(largeObjects()).isEqualTo(objects);
        assertThat(count("pdf_blob")).isEqualTo(blobs);
    }

    private int largeObjects() {
        return count("pg_largeobject_metadata");
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }
}
