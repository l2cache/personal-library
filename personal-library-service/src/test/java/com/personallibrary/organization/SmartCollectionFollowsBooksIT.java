package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.CatalogCriteria;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** A smart collection stores criteria, not books: its membership is the catalog search of the moment. */
@AutoConfigureMockMvc
class SmartCollectionFollowsBooksIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    CollectionMembership membership;

    private LibraryFixture library() {
        return new LibraryFixture(mvc, json);
    }

    private static UUID tagId(LibraryFixture lib, String name) throws Exception {
        for (JsonNode tag : lib.get("/api/tags?q=" + name).get("items")) {
            if (tag.get("name").asText().equals(name)) {
                return UUID.fromString(tag.get("id").asText());
            }
        }
        throw new AssertionError("no tag " + name);
    }

    private List<String> titles(LibraryFixture lib, String id) throws Exception {
        List<String> titles = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = lib.get("/api/collections/" + id + "/books?limit=2"
                    + (cursor == null ? "" : "&cursor=" + cursor));
            page.get("items").forEach(i -> titles.add(i.get("title").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        } while (cursor != null);
        return titles;
    }

    @Test
    void newMatchingBooksAppearAndUntaggingRemovesThemWithoutTouchingTheCollection() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        String tag = "smarttag" + unique;
        UUID tagId = UUID.fromString(lib.post("/api/tags", "{\"name\": \"" + tag + "\"}", 201).get("id").asText());
        UUID first = lib.upload("First " + unique, List.of("Writer " + unique), List.of(tag));
        JsonNode created = lib.post("/api/collections", "{\"name\": \"Follows " + unique
                + "\", \"kind\": \"SMART\", \"criteria\": {\"tagIds\": [\"" + tagId + "\"]}}", 201);
        String id = created.get("id").asText();
        assertThat(created.get("bookCount").asLong()).isEqualTo(1);
        long collectionRows = jdbc.sql("SELECT count(*) FROM collection_book").query(Long.class).single();
        String updatedAt = lib.get("/api/collections/" + id).get("updatedAt").asText();

        // a new matching book appears; the collection is not touched
        UUID second = lib.upload("Second " + unique, List.of("Writer " + unique), List.of(tag));
        assertThat(titles(lib, id)).containsExactlyInAnyOrder("First " + unique, "Second " + unique);
        assertThat(membership.bookIds(UUID.fromString(id))).containsExactlyInAnyOrder(first, second);
        assertThat(lib.get("/api/collections/" + id).get("updatedAt").asText()).isEqualTo(updatedAt);
        assertThat(jdbc.sql("SELECT count(*) FROM collection_book").query(Long.class).single())
                .isEqualTo(collectionRows);

        // untagging removes the book
        lib.delete("/api/books/" + first + "/tags/" + tagId, 200);
        assertThat(titles(lib, id)).containsExactly("Second " + unique);
        assertThat(lib.get("/api/collections/" + id).get("bookCount").asLong()).isEqualTo(1);
        // tagging again brings it back
        lib.post("/api/books/" + first + "/tags", "{\"name\": \"" + tag + "\"}", 200);
        assertThat(titles(lib, id)).hasSize(2);
    }

    @Test
    void aDeletedTagIsReportedNotSilentlyForgotten() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        String keep = "keep" + unique;
        String gone = "gone" + unique;
        lib.upload("Held " + unique, List.of("Writer " + unique), List.of(keep, gone));
        UUID keepId = tagId(lib, keep);
        UUID goneId = tagId(lib, gone);
        String id = lib.post("/api/collections", "{\"name\": \"Dangling " + unique
                + "\", \"kind\": \"SMART\", \"criteria\": {\"tagIds\": [\"" + keepId + "\", \"" + goneId + "\"]}}", 201)
                .get("id").asText();
        assertThat(lib.get("/api/collections/" + id).get("dangling").get("tagIds")).isEmpty();

        lib.delete("/api/tags/" + goneId, 204);
        JsonNode view = lib.get("/api/collections/" + id);
        assertThat(view.get("dangling").get("tagIds")).extracting(JsonNode::asText).containsExactly(goneId.toString());
        assertThat(view.get("criteria").get("tagIds")).hasSize(2); // the criteria are kept as saved
        // a saved search never widens: with a reference gone it holds nothing until repaired
        assertThat(view.get("state").asText()).isEqualTo("NEEDS_ATTENTION");
        assertThat(view.get("bookCount").asLong()).isZero();
        JsonNode page = lib.get("/api/collections/" + id + "/books");
        assertThat(page.get("items")).isEmpty();
        assertThat(page.get("dangling").get("tagIds")).hasSize(1);
        assertThat(membership.dangling(UUID.fromString(id)).tagIds()).containsExactly(goneId);
        assertThat(membership.bookIds(UUID.fromString(id))).isEmpty();

        // the owner removes the dead reference; the collection is clean again
        lib.patchJson("/api/collections/" + id, "{\"criteria\": {\"tagIds\": [\"" + keepId + "\"]}}", 200);
        JsonNode repaired = lib.get("/api/collections/" + id);
        assertThat(repaired.get("dangling").get("tagIds")).isEmpty();
        assertThat(repaired.get("state").asText()).isEqualTo("OK");
        assertThat(repaired.get("bookCount").asLong()).isEqualTo(1);
    }

    @Test
    void criteriaAreStoredAsVersionedJsonAndReadTolerantly() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        UUID book = lib.upload("Stored " + unique, List.of("Writer " + unique), List.of());
        String id = lib.post("/api/collections", "{\"name\": \"Stored " + unique
                + "\", \"kind\": \"SMART\", \"criteria\": {\"text\": \"Stored " + unique + "\", \"favorite\": false,"
                + " \"languages\": [\"en-GB\"]}}", 201).get("id").asText();
        String stored = jdbc.sql("SELECT criteria::text FROM collection WHERE id = :id").param("id", UUID.fromString(id))
                .query(String.class).single();
        JsonNode node = json.readTree(stored);
        assertThat(node.get("version").asInt()).isEqualTo(CatalogCriteria.CURRENT_VERSION);
        assertThat(node.get("languages").get(0).asText()).isEqualTo("en");
        assertThat(node.has("tagIds")).isFalse();

        // a row written by another writer: no version, an unknown property
        jdbc.sql("UPDATE collection SET criteria = CAST(:c AS jsonb) WHERE id = :id")
                .param("c", "{\"text\": \"Stored " + unique + "\", \"shelfColour\": \"red\"}")
                .param("id", UUID.fromString(id)).update();
        assertThat(membership.bookIds(UUID.fromString(id))).containsExactly(book);
    }

    @Test
    void invalidCollectionsAreRefused() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        lib.post("/api/collections", "{\"name\": \"Empty " + unique + "\", \"kind\": \"SMART\", \"criteria\": {}}", 400);
        lib.post("/api/collections", "{\"name\": \"None " + unique + "\", \"kind\": \"SMART\"}", 400);
        lib.post("/api/collections", "{\"name\": \"  \", \"kind\": \"MANUAL\"}", 400);
        lib.post("/api/collections", "{\"name\": \"Manual " + unique + "\", \"kind\": \"MANUAL\", \"criteria\":"
                + " {\"text\": \"x\"}}", 400);
        JsonNode bad = lib.post("/api/collections", "{\"name\": \"Bad " + unique
                + "\", \"kind\": \"SMART\", \"criteria\": {\"yearFrom\": 2000, \"yearTo\": 1990}}", 400);
        assertThat(bad.get("code").asText()).isEqualTo("CRITERIA_INVALID");
        String manual = lib.post("/api/collections", "{\"name\": \"Plain " + unique + "\", \"kind\": \"MANUAL\"}", 201)
                .get("id").asText();
        mvc.perform(patch("/api/collections/" + manual).contentType(MediaType.APPLICATION_JSON)
                .content("{\"criteria\": {\"text\": \"x\"}}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COLLECTION_NOT_SMART"));
    }
}
