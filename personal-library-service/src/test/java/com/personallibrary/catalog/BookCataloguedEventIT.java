package com.personallibrary.catalog;

import static com.personallibrary.UploadRequests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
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
class BookCataloguedEventIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void theEventIsPublishedWithTheBookAndItsPublicationCompletes() throws Exception {
        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "event.pdf",
                        "application/pdf", TestPdfFactory.pdf(1, "event-" + System.nanoTime())))
                        .file(metadata("{\"indexingMode\": \"BATCH\"}")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbc.sql("""
                SELECT count(*) FROM event_publication
                WHERE event_type LIKE '%BookCatalogued' AND serialized_event LIKE :id
                  AND completion_date IS NOT NULL AND listener_id LIKE '%BookCataloguedLogger%'""")
                .param("id", "%" + id + "%").query(Integer.class).single())
                .isEqualTo(1));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbc.sql("""
                SELECT count(*) FROM event_publication
                WHERE event_type LIKE '%BookCatalogued' AND serialized_event LIKE :id
                  AND completion_date IS NOT NULL""").param("id", "%" + id + "%").query(Integer.class).single())
                .isEqualTo(2));
        // one publication per listener: the catalog's logger and the processing pipeline's starter
        assertThat(jdbc.sql("SELECT serialized_event FROM event_publication WHERE serialized_event LIKE :id"
                + " AND listener_id LIKE '%BookCataloguedLogger%'")
                .param("id", "%" + id + "%").query(String.class).single()).contains("BATCH");
    }

    @Test
    void aRejectedUploadPublishesNothing() throws Exception {
        String marker = "rejected-event-" + System.nanoTime();
        int before = jdbc.sql("SELECT count(*) FROM event_publication").query(Integer.class).single();
        mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "event.pdf", "application/pdf",
                        TestPdfFactory.pdf(1, marker)))
                        .file(metadata("{\"tocPages\": \"4-9\"}")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT count(*) FROM event_publication").query(Integer.class).single())
                .isEqualTo(before);
    }
}
