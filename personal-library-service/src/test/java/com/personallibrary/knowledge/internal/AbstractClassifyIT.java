package com.personallibrary.knowledge.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import com.personallibrary.UploadRequests;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.StubBatchControl;
import com.personallibrary.processing.internal.JobEngine;
import com.personallibrary.processing.internal.StageRegistry;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Base of the classification tests: a generated book with text is uploaded (owner-supplied title and author, so there is
 * no identification call), the engine is driven by the test, and the offline answers are scripted through
 * {@link ClassifyStubs.Controls}.
 */
@AutoConfigureMockMvc
abstract class AbstractClassifyIT extends AbstractIntegrationTest {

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
    @Autowired
    ClassifyStubs.Controls controls;
    @Autowired
    BatchGateway batches;
    @Autowired
    StubBatchControl stubBatch;

    @Autowired
    com.personallibrary.organization.TagService tagService;
    @Autowired
    com.personallibrary.organization.CategoryService categoryService;

    /** The vocabulary and the taxonomy are shared by every test of the JVM; these tests need to know what is in them. */
    @org.junit.jupiter.api.BeforeEach
    void emptyVocabulary() {
        // the engine runs every due job of the database: a test sees only its own books
        jdbc.execute("TRUNCATE book CASCADE");
        for (var page = tagService.list(null, null, 500); !page.items().isEmpty();
                page = tagService.list(null, null, 500)) {
            page.items().forEach(t -> tagService.delete(t.id()));
        }
        // orphans of the model are hidden from the list, so the loop above does not see them
        jdbc.update("DELETE FROM book_tag WHERE rejected_by_user");
        jdbc.update("DELETE FROM tag WHERE NOT EXISTS (SELECT 1 FROM book_tag b WHERE b.tag_id = tag.id)");
        categoryService.tree().forEach(c -> categoryService.delete(c.id()));
        jdbc.update("DELETE FROM category_suggestion");
        jdbc.update("DELETE FROM category_suggestion_ban");
        jdbc.update("DELETE FROM tag_tombstone");
        controls.reset();
    }

    @AfterEach
    void resetStubs() {
        controls.reset();
        stubBatch.reset();
    }

    /** A book about Kotlin and domain modelling, uploaded with these owner tags, not yet processed. */
    UUID upload(String title, String mode, String... ownerTags) throws Exception {
        String tags = ownerTags.length == 0 ? "[]" : "[\"" + String.join("\",\"", ownerTags) + "\"]";
        String metadata = "{\"title\":\"" + title + "\",\"authors\":[\"Test Author\"],\"tags\":" + tags
                + (mode == null ? "" : ",\"indexingMode\":\"" + mode + "\"") + "}";
        String marker = "classify-" + System.nanoTime();
        byte[] pdf = TestPdfFactory.withText(marker, title, "Test Author",
                "Chapter 1 " + title + " begins with the idea of a domain language written in Kotlin",
                "Chapter 2 Kotlin builders model the domain with types",
                "Chapter 3 Testing the domain model with Kotlin");
        String body = mvc.perform(multipart("/api/books").file(UploadRequests.file("b.pdf", pdf))
                        .file(UploadRequests.metadata(metadata)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("id").asText());
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> jobCount(id) == registry.order().size());
        return id;
    }

    UUID uploadAndClassify(String title, String... ownerTags) throws Exception {
        UUID id = upload(title, null, ownerTags);
        engine.runUntilIdle();
        return id;
    }

    int jobCount(UUID book) {
        return jdbc.queryForObject("SELECT count(*) FROM processing_job WHERE book_id = ?", Integer.class, book);
    }

    String stageStatus(UUID book, String stage) {
        return jdbc.queryForObject("SELECT status FROM processing_job WHERE book_id = ? AND stage = ?", String.class,
                book, stage);
    }

    String stageSummary(UUID book, String stage) {
        return jdbc.queryForObject("SELECT summary FROM processing_job WHERE book_id = ? AND stage = ?", String.class,
                book, stage);
    }

    String indexingStatus(UUID book) {
        return jdbc.queryForObject("SELECT indexing_status FROM book WHERE id = ?", String.class, book);
    }

    /** The tags the book shows, name to source. */
    Map<String, String> tags(UUID book) throws Exception {
        JsonNode node = json.readTree(mvc.perform(get("/api/books/" + book + "/tags")).andReturn().getResponse()
                .getContentAsString());
        Map<String, String> tags = new TreeMap<>();
        node.get("tags").forEach(t -> tags.put(t.get("name").asText(), t.get("source").asText()));
        return tags;
    }

    JsonNode tag(UUID book, String name) throws Exception {
        JsonNode node = json.readTree(mvc.perform(get("/api/books/" + book + "/tags")).andReturn().getResponse()
                .getContentAsString());
        for (JsonNode t : node.get("tags")) {
            if (t.get("name").asText().equals(name)) {
                return t;
            }
        }
        throw new AssertionError("No tag " + name + " in " + node);
    }

    List<String> rejectedTags(UUID book) throws Exception {
        JsonNode node = json.readTree(mvc.perform(get("/api/books/" + book + "/tags")).andReturn().getResponse()
                .getContentAsString());
        List<String> names = new ArrayList<>();
        node.get("rejected").forEach(t -> names.add(t.get("name").asText()));
        return names;
    }

    /** Classifies again at the owner's request (the models are asked again) and runs the engine. */
    void reclassify(UUID book) throws Exception {
        mvc.perform(post("/api/books/" + book + "/classification/rerun")).andExpect(status().isAccepted());
        engine.runUntilIdle();
    }

    /** Runs the stage again the way a re-queue does: the stored answers stay. */
    void runAgain(UUID book) {
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now() WHERE book_id = ? "
                + "AND stage = 'CLASSIFY'", book);
        engine.runUntilIdle();
    }

    int calls(UUID book, String purpose, String mode) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = ? AND mode = ?",
                Integer.class, book, purpose, mode);
    }

    int decisionCalls(UUID book, String promptId) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND mode = 'DECISION' AND "
                + "prompt_id = ?", Integer.class, book, promptId);
    }

    /** One turn of the real loop in batch mode: the engine runs what is due, the poller follows the batches. */
    void turn() {
        engine.runUntilIdle();
        batches.pollDue();
        engine.runUntilIdle();
    }
}
