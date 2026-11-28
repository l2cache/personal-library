package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** A book can be in many manual collections; each keeps its own order. */
@AutoConfigureMockMvc
class ManualCollectionsIT extends AbstractIntegrationTest {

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

    private String create(LibraryFixture lib, String name) throws Exception {
        return lib.post("/api/collections", "{\"name\": \"" + name + "\", \"kind\": \"MANUAL\"}", 201).get("id")
                .asText();
    }

    private List<String> titles(String collectionId) throws Exception {
        List<String> titles = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = library().get("/api/collections/" + collectionId + "/books?limit=2"
                    + (cursor == null ? "" : "&cursor=" + cursor));
            page.get("items").forEach(i -> titles.add(i.get("title").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        } while (cursor != null);
        return titles;
    }

    @Test
    void theSameBookIsInFourCollectionsAtOnce() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        UUID book = lib.upload("Domain-Driven Design " + unique, List.of("Evans " + unique), List.of());
        List<String> names = List.of("Java " + unique, "Software Architecture " + unique,
                "Domain-Driven Design " + unique, "Recommended Reading " + unique);
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            String id = create(lib, name);
            ids.add(id);
            JsonNode after = lib.put("/api/collections/" + id + "/books/" + book, "", 200);
            assertThat(after.get("bookCount").asLong()).isEqualTo(1);
        }
        JsonNode of = lib.get("/api/books/" + book + "/collections").get("items");
        assertThat(of).extracting(n -> n.get("name").asText()).containsExactlyInAnyOrderElementsOf(names);
        for (String id : ids) {
            assertThat(titles(id)).containsExactly("Domain-Driven Design " + unique);
            assertThat(membership.bookIds(UUID.fromString(id))).containsExactly(book);
        }
        // adding again changes nothing; removing from one leaves the other three
        lib.put("/api/collections/" + ids.get(0) + "/books/" + book, "", 200);
        assertThat(lib.get("/api/collections/" + ids.get(0)).get("bookCount").asLong()).isEqualTo(1);
        lib.delete("/api/collections/" + ids.get(0) + "/books/" + book, 200);
        assertThat(lib.get("/api/books/" + book + "/collections").get("items")).hasSize(3);
        // deleting a collection keeps the book
        lib.delete("/api/collections/" + ids.get(1), 204);
        assertThat(lib.get("/api/books/" + book + "/collections").get("items")).hasSize(2);
        assertThat(lib.get("/api/books/" + book).get("id").asText()).isEqualTo(book.toString());
    }

    @Test
    void membersKeepTheOwnersOrderAndCanBeMoved() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        UUID a = lib.upload("Alpha " + unique, "Writer " + unique);
        UUID b = lib.upload("Beta " + unique, "Writer " + unique);
        UUID c = lib.upload("Gamma " + unique, "Writer " + unique);
        String id = create(lib, "Ordered " + unique);
        lib.put("/api/collections/" + id + "/books/" + c, "", 200);
        lib.put("/api/collections/" + id + "/books/" + a, "", 200);
        lib.put("/api/collections/" + id + "/books/" + b, "{\"position\": 0}", 200);
        assertThat(titles(id)).containsExactly("Beta " + unique, "Gamma " + unique, "Alpha " + unique);
        lib.put("/api/collections/" + id + "/books/" + b, "{\"position\": 99}", 200);
        assertThat(titles(id)).containsExactly("Gamma " + unique, "Alpha " + unique, "Beta " + unique);
        lib.delete("/api/collections/" + id + "/books/" + c, 200);
        assertThat(titles(id)).containsExactly("Alpha " + unique, "Beta " + unique);
        assertThat(jdbc.sql("SELECT position FROM collection_book WHERE collection_id = :id ORDER BY position")
                .param("id", UUID.fromString(id)).query(Integer.class).list()).containsExactly(0, 1);
        lib.put("/api/collections/" + id + "/books/" + a, "{\"position\": -1}", 400);
    }

    @Test
    void namesAreUniqueAndSmartCollectionsTakeNoManualBooks() throws Exception {
        LibraryFixture lib = library();
        String unique = String.valueOf(System.nanoTime());
        create(lib, "Same " + unique);
        mvc.perform(post("/api/collections").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"  same " + unique + "\", \"kind\": \"MANUAL\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COLLECTION_EXISTS"));
        UUID book = lib.upload("Any " + unique, "Writer " + unique);
        JsonNode smart = lib.post("/api/collections",
                "{\"name\": \"Smart " + unique + "\", \"kind\": \"SMART\", \"criteria\": {\"text\": \"Any " + unique
                        + "\"}}", 201);
        mvc.perform(put("/api/collections/" + smart.get("id").asText() + "/books/" + book))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COLLECTION_NOT_MANUAL"));
        mvc.perform(get("/api/collections/" + UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COLLECTION_NOT_FOUND"));
        mvc.perform(put("/api/collections/" + UUID.randomUUID() + "/books/" + book)).andExpect(status().isNotFound());
    }
}
