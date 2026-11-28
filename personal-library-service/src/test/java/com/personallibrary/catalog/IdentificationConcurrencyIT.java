package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfBlobStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/** Identification racing with owner corrections, indexing progress, recovery and a second identification. */
@AutoConfigureMockMvc
class IdentificationConcurrencyIT extends AbstractIntegrationTest {

    private static final String EMPTY = "{\"title\":null,\"subtitle\":null,\"authors\":[],\"edition\":null,"
            + "\"publisher\":null,\"year\":null,\"isbn\":null,\"language\":null,\"description\":null}";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    EligibilityPolicy policy;
    @Autowired
    CacheDirectory cache;
    @Autowired
    BookRepository books;
    @Autowired
    PdfBlobStore blobStore;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    PdfExtractor extractor;
    @Autowired
    ApplicationEventPublisher events;
    @Autowired
    IdentificationRecovery recovery;
    @Autowired
    IdentificationService identification;
    @Autowired
    IndexingProgress indexing;
    @MockitoSpyBean
    IdentifyBookStubResponder responder;
    @MockitoSpyBean
    AuthorDirectory authors;

    private static byte[] titlePage() {
        return TestPdfFactory.withText("conc-" + System.nanoTime(), null, null,
                "Artificial Intelligence with Power BI - take your data analytics skills to the next level by "
                        + "leveraging the AI capabilities in Power BI - Mary-Jo Diepeveen - Copyright 2022 Packt "
                        + "Publishing - All rights reserved. No part of this book may be reproduced without permission.");
    }

    private UUID uploadThatCrashes(String filename, byte[] pdf) throws Exception {
        UploadService service = new UploadService(policy, blobStore, cache, books, extractor,
                mock(IdentificationService.class), authors, jdbc, events, transactionManager);
        return service.upload(filename, "application/pdf", pdf.length, new ByteArrayInputStream(pdf)).id();
    }

    private String state(UUID id) {
        return jdbc.sql("SELECT identification_state FROM book WHERE id = :id").param("id", id).query(String.class)
                .single();
    }

    private int calls(UUID id) {
        return jdbc.sql("SELECT count(*) FROM llm_call WHERE book_id = :id").param("id", id).query(Integer.class)
                .single();
    }

    /** Runs {@code action} on another thread once, right before the first save of the identification is prepared. */
    private void duringApply(ThrowingRunnable action) {
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            if (done.compareAndSet(false, true)) {
                ExecutorService pool = Executors.newSingleThreadExecutor();
                try {
                    pool.submit(() -> {
                        action.run();
                        return null;
                    }).get(30, TimeUnit.SECONDS);
                } finally {
                    pool.shutdownNow();
                }
            }
            return invocation.callRealMethod();
        }).when(authors).resolve(any());
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    void anOwnerCorrectionDuringTheSaveWinsAndTheModelAnswerIsNotLost() throws Exception {
        JsonNode book = json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file",
                        "race.pdf", "application/pdf", titlePage()))).andReturn().getResponse().getContentAsString());
        UUID id = UUID.fromString(book.get("id").asText());
        int before = calls(id);
        duringApply(() -> mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\": \"Owner Title\"}")).andExpect(status().isOk()));
        doReturn("{\"title\":\"Model Title\",\"subtitle\":null,\"authors\":[\"Model Author\"],\"edition\":null,"
                + "\"publisher\":\"Racing Press\",\"year\":null,\"isbn\":null,\"language\":null,\"description\":null}")
                .when(responder).respond(any());

        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("IDENTIFIED"))
                .andExpect(jsonPath("$.book.title").value("Owner Title"))
                .andExpect(jsonPath("$.book.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.book.publisher").value("Racing Press"))
                .andExpect(jsonPath("$.book.authors[0].name").value("Model Author"));

        assertThat(calls(id)).as("one model call, not a second one for the retry of the save").isEqualTo(before + 1);
    }

    @Test
    void anIndexingStatusChangeDuringTheSaveIsNotOverwritten() throws Exception {
        JsonNode book = json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file",
                        "race-status.pdf", "application/pdf", titlePage()))).andReturn().getResponse()
                .getContentAsString());
        UUID id = UUID.fromString(book.get("id").asText());
        String start = jdbc.sql("SELECT indexing_status FROM book WHERE id = :id").param("id", id)
                .query(String.class).single();
        IndexingStatus target = start.equals("READY") ? IndexingStatus.FAILED : IndexingStatus.READY;
        duringApply(() -> indexing.setStatus(new BookId(id), target));

        mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.book.indexingStatus").value(target.name()));

        assertThat(jdbc.sql("SELECT indexing_status FROM book WHERE id = :id").param("id", id).query(String.class)
                .single()).isEqualTo(target.name());
        assertThat(jdbc.sql("SELECT status FROM book_card WHERE book_id = :id").param("id", id).query(String.class)
                .single()).isEqualTo(target.name());
    }

    @Test
    void recoveryOfAPendingBookFollowsTheNewRules() throws Exception {
        UUID empty = uploadThatCrashes("Crash Empty.pdf", titlePage());
        doReturn(EMPTY).when(responder).respond(any());

        int completed = recovery.recover(List.of(empty));

        assertThat(completed).isEqualTo(1);
        assertThat(state(empty)).isEqualTo("FALLBACK");
        assertThat(jdbc.sql("SELECT identification_failure FROM book WHERE id = :id").param("id", empty)
                .query(String.class).single()).contains("The model returned no title");
        assertThat(jdbc.sql("SELECT catalog_ready_at IS NOT NULL FROM book WHERE id = :id").param("id", empty)
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void identifyingAgainWhileRecoveryWorksOnTheSameBookIsRefusedAndRecoveryStillCompletes() throws Exception {
        UUID id = uploadThatCrashes("Crash Busy.pdf", titlePage());
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            inside.countDown();
            release.await(30, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(responder).respond(any());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> recovered = pool.submit(() -> recovery.recover(List.of(id)));
            assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();

            mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("BOOK_IDENTIFICATION_IN_PROGRESS"));
            // complete() while another run is busy leaves the book alone and makes no model call.
            Book unchanged = identification.complete(id, null).orElseThrow();
            assertThat(unchanged.catalogReady()).isFalse();
            assertThat(recovery.recover(List.of(id))).as("not a completion").isZero();

            release.countDown();
            assertThat(recovered.get(30, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(state(id)).isEqualTo("IDENTIFIED");
        assertThat(calls(id)).isEqualTo(1);
    }

    @Test
    void anEmptyAnswerWhileTheOwnerSuppliedEverythingIsReportedNeutrallyAndKeepsTheNewestCall() throws Exception {
        JsonNode book = json.readTree(mvc.perform(multipart("/api/books").file(new MockMultipartFile("file",
                        "owner-all.pdf", "application/pdf", titlePage())).file(
                        com.personallibrary.UploadRequests.metadata(
                                "{\"title\": \"Owner Title\", \"authors\": [\"Owner Author\"]}")))
                .andReturn().getResponse().getContentAsString());
        UUID id = UUID.fromString(book.get("id").asText());
        assertThat(book.get("identificationState").asText()).isEqualTo("SUPPLIED");

        doReturn(EMPTY).when(responder).respond(any());
        String body = mvc.perform(post("/api/books/" + id + "/identification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("KEPT"))
                .andExpect(jsonPath("$.book.identificationState").value("SUPPLIED")).andReturn().getResponse()
                .getContentAsString();
        JsonNode result = json.readTree(body);

        assertThat(result.get("message").asText()).startsWith("The model returned nothing")
                .doesNotContain("no title");
        assertThat(result.get("callId").isNull()).isFalse();
        assertThat(result.get("book").get("identificationCallId").asText()).isEqualTo(result.get("callId").asText());
    }
}
