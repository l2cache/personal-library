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

    /** The layout that came back empty on the owner's library: a printed-book title page followed by its copyright page. */
    private static byte[] packtTitlePages() {
        return TestPdfFactory.withText("live-packt-" + System.nanoTime(), null, null,
                "Artificial Intelligence with Power BI - Take your data analytics skills to the next level by"
                        + " leveraging the AI capabilities in Power BI - Mary-Jo Diepeveen - BIRMINGHAM-MUMBAI",
                "Artificial Intelligence with Power BI - Copyright 2022 Packt Publishing - All rights reserved."
                        + " No part of this book may be reproduced, stored in a retrieval system, or transmitted in any"
                        + " form or by any means, without the prior written permission of the publisher.",
                "Publishing Product Manager: Reshma Raman - First published: April 2022 - Published by Packt"
                        + " Publishing Ltd.");
    }

    @Test
    void aPrintedBookTitlePageIsIdentifiedAndStaysIdentifiedWhenAskedAgain() throws Exception {
        runRepeatedly("title page", "packt0001.pdf", packtTitlePages(), "power bi", "Diepeveen", 5);
    }

    @Test
    void theTextFixtureIsIdentifiedReliably() throws Exception {
        byte[] pdf = TestPdfFactory.withText("live-repeat-" + System.nanoTime(), null, null, "Domain-Driven Design",
                "Tackling Complexity in the Heart of Software", "Eric Evans",
                "Copyright 2003 by Eric Evans. Published by Addison-Wesley. ISBN 978-0-321-12521-7.");
        runRepeatedly("text", "scan0044.pdf", pdf, "domain-driven design", "Evans", 5);
    }

    @Test
    void theImageOnlyFixtureIsIdentifiedReliably() throws Exception {
        byte[] pdf = TestPdfFactory.scanned("live-repeat-scan-" + System.nanoTime(), "Domain-Driven Design",
                "Tackling Complexity in the Heart of Software", "Eric Evans");
        runRepeatedly("image only", "scan0045.pdf", pdf, "domain", "Evans", 5);
    }

    /** Uploads the PDF and identifies it again {@code runs - 1} times; every run must find the title and the author. */
    private void runRepeatedly(String label, String filename, byte[] pdf, String titlePart, String authorPart, int runs)
            throws Exception {
        JsonNode book = json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", filename,
                        "application/pdf", pdf))).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString());
        UUID id = UUID.fromString(book.get("id").asText());
        for (int run = 1; run <= runs; run++) {
            if (run > 1) {
                book = json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .post("/api/books/" + id + "/identification")).andExpect(status().isOk()).andReturn()
                        .getResponse().getContentAsString()).get("book");
            }
            assertThat(book.get("identificationState").asText()).as(label + " run " + run).isEqualTo("IDENTIFIED");
            assertThat(book.get("title").asText().toLowerCase()).as(label + " run " + run).contains(titlePart);
            assertThat(book.get("authors").get(0).get("name").asText()).as(label + " run " + run).contains(authorPart);
        }
        Map<String, Object> usage = jdbc.sql("""
                SELECT count(*) AS calls, sum(input_tokens) AS input, sum(output_tokens) AS output
                FROM llm_call WHERE book_id = :id AND purpose = 'IDENTIFY_BOOK'""").param("id", id).query()
                .singleRow();
        System.out.println("LIVE repeat (" + label + "): runs=" + runs + " usage=" + usage);
        assertThat(((Number) usage.get("calls")).intValue()).as(label + " needed no repeated attempt").isEqualTo(runs);
    }
}
