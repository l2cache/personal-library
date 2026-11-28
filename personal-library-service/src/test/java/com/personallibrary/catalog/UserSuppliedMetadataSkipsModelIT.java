package com.personallibrary.catalog;

import static com.personallibrary.UploadRequests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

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
class UserSuppliedMetadataSkipsModelIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    private static MockMultipartFile file(String name, int pages) {
        return new MockMultipartFile("file", name, "application/pdf",
                TestPdfFactory.pdf(pages, name + System.nanoTime()));
    }

    private int llmCalls(UUID book) {
        return jdbc.sql("SELECT count(*) FROM llm_call WHERE book_id = :id").param("id", book)
                .query(Integer.class).single();
    }

    @Test
    void titleAndAuthorsSkipTheModelAndEveryFieldIsUserSourced() throws Exception {
        String body = mvc.perform(multipart("/api/books").file(file("skip.pdf", 12))
                        .file(metadata("""
                                {"title": "Refactoring", "authors": ["Martin Fowler", "Kent Beck"],
                                 "tocPages": "3-5, 9", "tags": ["Design", "design", "Patterns"],
                                 "indexingMode": "BATCH"}""")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Refactoring"))
                .andExpect(jsonPath("$.authors[0].name").value("Martin Fowler"))
                .andExpect(jsonPath("$.authors[1].name").value("Kent Beck"))
                .andExpect(jsonPath("$.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.sources.AUTHORS").value("USER"))
                .andExpect(jsonPath("$.identificationState").value("SUPPLIED"))
                .andExpect(jsonPath("$.indexingMode").value("BATCH"))
                .andExpect(jsonPath("$.tocPages[0].from").value(3))
                .andExpect(jsonPath("$.tocPages[0].to").value(5))
                .andExpect(jsonPath("$.tocPages[1].from").value(9))
                .andExpect(jsonPath("$.tocPages[1].to").value(9))
                .andExpect(jsonPath("$.tags.length()").value(2))
                .andExpect(jsonPath("$.tags[0].source").value("USER"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());

        assertThat(llmCalls(id)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = 'IDENTIFY_BOOK' AND request::text LIKE :m")
                .param("m", "%Refactoring%").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM book_tag WHERE book_id = :id AND source = 'USER'")
                .param("id", id).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void onlyATitleStillAsksTheModelButKeepsTheTitle() throws Exception {
        String body = mvc.perform(multipart("/api/books").file(file("only-title.pdf", 2))
                        .file(metadata("{\"title\": \"My Own Title\"}")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("My Own Title"))
                .andExpect(jsonPath("$.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.authors[0].name").value("Stub Author"))
                .andExpect(jsonPath("$.sources.AUTHORS").value("MODEL"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());

        assertThat(llmCalls(id)).isEqualTo(1);
    }

    @Test
    void invalidMetadataIsRejectedAndLeavesNothingBehind() throws Exception {
        int before = jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single();

        mvc.perform(multipart("/api/books").file(file("bad1.pdf", 3))
                        .file(metadata("{\"tocPages\": \"two-five\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UPLOAD_INVALID_METADATA"));
        mvc.perform(multipart("/api/books").file(file("bad2.pdf", 3))
                        .file(metadata("{\"tocPages\": \"2-9\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UPLOAD_INVALID_METADATA"));
        mvc.perform(multipart("/api/books").file(file("bad3.pdf", 3))
                        .file(metadata("{\"indexingMode\": \"SOMETIMES\"}")))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/books").file(file("bad4.pdf", 3))
                        .file(metadata("{\"title\": \"" + "x".repeat(501) + "\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UPLOAD_INVALID_METADATA"));
        mvc.perform(multipart("/api/books").file(file("bad5.pdf", 3))
                        .file(metadata("{\"tags\": [\"" + "t".repeat(65) + "\"]}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UPLOAD_INVALID_METADATA"));

        assertThat(jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single())
                .isEqualTo(before);
    }
}
