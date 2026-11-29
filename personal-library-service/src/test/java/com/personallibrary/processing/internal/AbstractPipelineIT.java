package com.personallibrary.processing.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.UploadRequests;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.ObjectMapper;

import org.awaitility.Awaitility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Base of the pipeline tests: the application runs without polling threads; a test queues work by uploading and runs
 * it with {@link JobEngine#runUntilIdle()}.
 */
@AutoConfigureMockMvc
abstract class AbstractPipelineIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JobEngine engine;
    @Autowired
    StageRegistry registry;

    /**
     * The engine runs every due job of the database, and the stub vendor's switches are global to the context: a test
     * sees only its own books. (The library is emptied for every class by {@code AbstractIntegrationTest}; here also
     * between the tests of a class.)
     */
    @org.junit.jupiter.api.BeforeEach
    void emptyLibraryBeforeEachTest() {
        com.personallibrary.LibraryReset.empty(jdbc);
    }

    /** Uploads a PDF (owner-supplied title and author, so no model call) and waits until its jobs are queued. */
    UUID upload(byte[] pdf, String extraMetadata) throws Exception {
        String metadata = "{\"title\":\"Pipeline test\",\"authors\":[\"Test Author\"]"
                + (extraMetadata.isEmpty() ? "" : "," + extraMetadata) + "}";
        String body = mvc.perform(multipart("/api/books").file(UploadRequests.file("b.pdf", pdf))
                        .file(UploadRequests.metadata(metadata)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> jobCount(id) == registry.order().size());
        return id;
    }

    UUID upload(byte[] pdf) throws Exception {
        return upload(pdf, "");
    }

    int jobCount(UUID book) {
        return jdbc.queryForObject("SELECT count(*) FROM processing_job WHERE book_id = ?", Integer.class, book);
    }

    Map<String, String> jobStatuses(UUID book) {
        Map<String, String> result = new java.util.TreeMap<>();
        jdbc.query("SELECT stage, status FROM processing_job WHERE book_id = ?",
                rs -> {
                    result.put(rs.getString(1), rs.getString(2));
                }, book);
        return result;
    }

    String indexingStatus(UUID book) {
        return jdbc.queryForObject("SELECT indexing_status FROM book WHERE id = ?", String.class, book);
    }

    List<String> labels(UUID book) {
        return jdbc.query("SELECT printed_label FROM book_page_active WHERE book_id = ? ORDER BY page_no",
                (rs, n) -> rs.getString(1), book);
    }

    BookId bookId(UUID id) {
        return new BookId(id);
    }
}
