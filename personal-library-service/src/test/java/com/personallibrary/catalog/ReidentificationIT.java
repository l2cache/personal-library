package com.personallibrary.catalog;

import static com.personallibrary.UploadRequests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A model answer without a title is not an identification; identifying again is possible in every state and a worse
 * answer never erases a better earlier one.
 */
@AutoConfigureMockMvc
class ReidentificationIT extends AbstractIntegrationTest {

    private static final String EMPTY = "{\"title\":null,\"subtitle\":null,\"authors\":[],\"edition\":null,"
            + "\"publisher\":null,\"year\":null,\"isbn\":null,\"language\":null,\"description\":null}";
    private static final String AUTHORS_ONLY = "{\"title\":null,\"subtitle\":null,\"authors\":[\"Only Author\"],"
            + "\"edition\":null,\"publisher\":null,\"year\":null,\"isbn\":null,\"language\":null,\"description\":null}";
    private static final String PUBLISHER_CHANGED = "{\"title\":\"Better Title\",\"subtitle\":null,"
            + "\"authors\":[\"Stub Author\"],\"edition\":null,\"publisher\":\"New Press\",\"year\":null,\"isbn\":null,"
            + "\"language\":null,\"description\":null}";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;
    @MockitoSpyBean
    IdentifyBookStubResponder responder;

    /** A PDF with a title page worth identifying (more than 200 characters of text). */
    private static byte[] titlePage() {
        return TestPdfFactory.withText("reid-" + System.nanoTime(), null, null,
                "Artificial Intelligence with Power BI - take your data analytics skills to the next level by "
                        + "leveraging the AI capabilities in Power BI - Mary-Jo Diepeveen - Copyright 2022 Packt "
                        + "Publishing - All rights reserved. No part of this book may be reproduced without permission.");
    }

    private JsonNode upload(String filename, byte[] pdf) throws Exception {
        return json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", filename,
                        "application/pdf", pdf))).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString());
    }

    private int callsOf(String id) {
        return jdbc.sql("SELECT count(*) FROM llm_call WHERE book_id = :id").param("id", UUID.fromString(id))
                .query(Integer.class).single();
    }

    @Test
    void anEmptyAnswerTwiceIsNotAnIdentification() throws Exception {
        doReturn(EMPTY).when(responder).respond(any());

        JsonNode book = upload("empty-twice.pdf", titlePage());

        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");
        assertThat(book.get("identificationFailure").asText()).contains("The model returned no title")
                .contains("2 attempts");
        assertThat(book.get("title").asText()).isEqualTo("empty-twice");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("FILENAME");
        assertThat(callsOf(book.get("id").asText())).isEqualTo(2);
        assertThat(book.get("identificationCallId").isNull()).isFalse();
    }

    @Test
    void anEmptyAnswerIsRepeatedOnceWithinTheSameRequest() throws Exception {
        doReturn(EMPTY).doCallRealMethod().when(responder).respond(any());

        JsonNode book = upload("empty-once.pdf", titlePage());

        assertThat(book.get("identificationState").asText()).isEqualTo("IDENTIFIED");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("MODEL");
        assertThat(callsOf(book.get("id").asText())).isEqualTo(2);
    }

    @Test
    void anEmptyAnswerToATrivialInputIsNotRepeatedButStillNotIdentified() throws Exception {
        doReturn(EMPTY).when(responder).respond(any());

        JsonNode book = upload("trivial.pdf", TestPdfFactory.withText("trivial-" + System.nanoTime(), null, null, "Hello"));

        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");
        assertThat(callsOf(book.get("id").asText())).isEqualTo(1);
    }

    @Test
    void authorsWithoutATitleAreKeptButTheBookIsNotIdentified() throws Exception {
        doReturn(AUTHORS_ONLY).when(responder).respond(any());

        JsonNode book = upload("authors-only.pdf", titlePage());

        assertThat(book.get("identificationState").asText()).isEqualTo("FALLBACK");
        assertThat(book.get("identificationFailure").asText()).isEqualTo("The model returned no title");
        assertThat(book.get("authors").get(0).get("name").asText()).isEqualTo("Only Author");
        assertThat(book.get("sources").get("AUTHORS").asText()).isEqualTo("MODEL");
        assertThat(book.get("sources").get("TITLE").asText()).isEqualTo("FILENAME");
        assertThat(callsOf(book.get("id").asText())).isEqualTo(1);
    }

    @Test
    void anOwnerTitleWithAuthorsFromTheModelIsIdentified() throws Exception {
        doReturn(AUTHORS_ONLY).when(responder).respond(any());
        var request = multipart("/api/books").file(new MockMultipartFile("file", "owner-title.pdf",
                "application/pdf", titlePage())).file(metadata("{\"title\": \"Owner Title\"}"));

        JsonNode book = json.readTree(mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString());

        assertThat(book.get("identificationState").asText()).isEqualTo("IDENTIFIED");
        assertThat(book.get("authors").get(0).get("name").asText()).isEqualTo("Only Author");
    }

    @Test
    void identifyingAgainWorksForAnIdentifiedBookAndKeepsWhatTheOwnerSet() throws Exception {
        JsonNode book = upload("again.pdf", titlePage());
        String id = book.get("id").asText();
        assertThat(book.get("identificationState").asText()).isEqualTo("IDENTIFIED");
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\": \"Owner Title\"}"))
                .andExpect(status().isOk());

        doReturn(PUBLISHER_CHANGED).when(responder).respond(any());
        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("IDENTIFIED"))
                .andExpect(jsonPath("$.callId").isNotEmpty())
                .andExpect(jsonPath("$.book.title").value("Owner Title"))
                .andExpect(jsonPath("$.book.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.book.publisher").value("New Press"))
                .andExpect(jsonPath("$.book.sources.PUBLISHER").value("MODEL"));
    }

    @Test
    void aWorseAnswerNeverErasesAnEarlierGoodOne() throws Exception {
        JsonNode book = upload("keep.pdf", titlePage());
        String id = book.get("id").asText();
        assertThat(book.get("title").asText()).isEqualTo("keep");
        assertThat(book.get("publisher").asText()).isEqualTo("Stub Press");

        // An empty answer (twice): the earlier result is kept and the run says so.
        doReturn(EMPTY).when(responder).respond(any());
        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("KEPT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("no title")))
                .andExpect(jsonPath("$.book.identificationState").value("IDENTIFIED"))
                .andExpect(jsonPath("$.book.title").value("keep"))
                .andExpect(jsonPath("$.book.sources.TITLE").value("MODEL"))
                .andExpect(jsonPath("$.book.publisher").value("Stub Press"))
                .andExpect(jsonPath("$.book.authors[0].name").value("Stub Author"));

        // A vendor failure: the same.
        doAnswer(i -> {
            throw new IllegalStateException("vendor is down");
        }).when(responder).respond(any());
        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("KEPT"))
                .andExpect(jsonPath("$.book.identificationState").value("IDENTIFIED"))
                .andExpect(jsonPath("$.book.sources.TITLE").value("MODEL"));

        // A partial answer fills only what it has: the missing publisher stays, the new author list replaces the old.
        doReturn(AUTHORS_ONLY).when(responder).respond(any());
        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("IDENTIFIED"))
                .andExpect(jsonPath("$.book.title").value("keep"))
                .andExpect(jsonPath("$.book.publisher").value("Stub Press"))
                .andExpect(jsonPath("$.book.authors[0].name").value("Only Author"));
    }

    @Test
    void aSecondIdentificationWhileOneRunsIsRefused() throws Exception {
        JsonNode book = upload("busy.pdf", titlePage());
        String id = book.get("id").asText();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            inside.countDown();
            release.await(30, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(responder).respond(any());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> first = pool.submit(() -> mvc.perform(post("/api/books/" + id + "/identification"))
                    .andReturn().getResponse().getStatus());
            assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();

            mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("BOOK_IDENTIFICATION_IN_PROGRESS"));

            release.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            release.countDown();
            pool.shutdownNow();
            doCallRealMethod().when(responder).respond(any());
        }
    }
}
