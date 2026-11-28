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

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Opt-in: uploads a generated PDF whose first pages look like a title and copyright page and lets the real model
 * identify it ({@code .\gradlew.bat liveTest}, needs {@code PL_ANTHROPIC_API_KEY}). Costs a few thousand tokens.
 */
@Tag("live")
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
class IdentifyBookLiveTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void theRealModelIdentifiesABookFromItsFirstPages() throws Exception {
        byte[] pdf = TestPdfFactory.withText("live-identify-" + System.nanoTime(), null, null,
                "Domain-Driven Design",
                "Tackling Complexity in the Heart of Software",
                "Eric Evans",
                "Copyright 2003 by Eric Evans. Published by Addison-Wesley. ISBN 978-0-321-12521-7.");

        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "scan0042.pdf",
                        "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode book = json.readTree(body);
        UUID id = UUID.fromString(book.get("id").asText());

        Map<String, Object> call = jdbc.sql("""
                SELECT vendor, model, status, input_tokens, output_tokens, purpose, (vendor_requested <> vendor) AS substituted
                FROM llm_call WHERE book_id = :id""").param("id", id).query().singleRow();
        System.out.println("LIVE identify: title='" + book.get("title").asText() + "' authors="
                + book.get("authors") + " year=" + book.get("publicationYear") + " publisher="
                + book.get("publisher") + " sources=" + book.get("sources") + " call=" + call);

        assertThat(call).containsEntry("purpose", "IDENTIFY_BOOK").containsEntry("status", "SUCCEEDED")
                .containsEntry("vendor", "anthropic").containsEntry("substituted", false);
        assertThat(book.get("title").asText().toLowerCase()).contains("domain-driven design");
        assertThat(book.get("authors").get(0).get("name").asText()).contains("Evans");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("MODEL");
    }

    @Test
    void theRealModelReadsTheTitleFromTheCoverImageOfAPdfWithoutText() throws Exception {
        byte[] pdf = TestPdfFactory.scanned("live-scan-" + System.nanoTime(), "Domain-Driven Design",
                "Tackling Complexity in the Heart of Software", "Eric Evans");

        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "scan0043.pdf",
                        "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode book = json.readTree(body);
        UUID id = UUID.fromString(book.get("id").asText());

        Map<String, Object> call = jdbc.sql("""
                SELECT vendor, model, status, input_tokens, output_tokens,
                       request -> 'attachments' -> 0 ->> 'mediaType' AS media_type,
                       request -> 'attachments' -> 0 ->> 'source' AS source
                FROM llm_call WHERE book_id = :id""").param("id", id).query().singleRow();
        System.out.println("LIVE identify (image only): state=" + book.get("identificationState") + " title='"
                + book.get("title").asText() + "' authors=" + book.get("authors") + " sources="
                + book.get("sources") + " call=" + call);

        assertThat(call).containsEntry("status", "SUCCEEDED").containsEntry("vendor", "anthropic")
                .containsEntry("media_type", "image/png").containsEntry("source", "book:" + id + "/COVER");
        assertThat(book.get("identificationState").asText()).isEqualTo("IDENTIFIED");
        assertThat(book.get("title").asText().toLowerCase()).contains("domain");
        assertThat(book.get("authors").get(0).get("name").asText()).contains("Evans");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("MODEL");
    }
}
