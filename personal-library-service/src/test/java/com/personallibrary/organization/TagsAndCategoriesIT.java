package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class TagsAndCategoriesIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    BookTagging tagging;

    private LibraryFixture library() {
        return new LibraryFixture(mvc, json);
    }

    private static List<String> names(JsonNode tags) {
        List<String> names = new ArrayList<>();
        tags.get("tags").forEach(t -> names.add(t.get("name").asText()));
        return names;
    }

    private List<UUID> cardTags(UUID book) {
        return jdbc.sql("SELECT unnest(tag_ids) FROM book_card WHERE book_id = :id").param("id", book)
                .query(UUID.class).list();
    }

    @Test
    void ownerTagsAreAttachedReplacedAndShareOneVocabulary() throws Exception {
        LibraryFixture library = library();
        UUID first = library.upload("Tagged One " + System.nanoTime(), List.of("Tagger"), List.of("Alpha Tag", "alpha tag"));
        UUID second = library.upload("Tagged Two " + System.nanoTime(), List.of("Tagger"), List.of());

        JsonNode tags = library.get("/api/books/" + first + "/tags");
        assertThat(names(tags)).containsExactly("Alpha Tag");
        assertThat(tags.get("tags").get(0).get("source").asText()).isEqualTo("USER");

        library.put("/api/books/" + second + "/tags", "{\"names\": [\"ALPHA TAG\", \"Beta Tag\"]}", 200);
        assertThat(names(library.get("/api/books/" + second + "/tags"))).containsExactly("Alpha Tag", "Beta Tag");

        JsonNode vocabulary = library.get("/api/tags?q=alpha");
        assertThat(vocabulary.get("items")).hasSize(1);
        assertThat(vocabulary.get("items").get(0).get("bookCount").asInt()).isEqualTo(2);
        assertThat(vocabulary.get("items").get(0).get("origin").asText()).isEqualTo("USER");

        library.put("/api/books/" + second + "/tags", "{\"names\": [\"Beta Tag\"]}", 200);
        assertThat(names(library.get("/api/books/" + second + "/tags"))).containsExactly("Beta Tag");
        assertThat(cardTags(second)).hasSize(1);
        library.put("/api/books/" + second + "/tags", "{\"names\": []}", 200);
        assertThat(cardTags(second)).isEmpty();

        library.put("/api/books/" + first + "/tags", "{\"names\": [\"" + "x".repeat(65) + "\"]}", 400);
        library.put("/api/books/00000000-0000-7000-8000-000000000000/tags", "{\"names\": []}", 404);
    }

    @Test
    void renameDescribeAndDeleteTags() throws Exception {
        LibraryFixture library = library();
        String unique = "Gamma" + System.nanoTime();
        UUID book = library.upload("Tag Admin " + System.nanoTime(), List.of("Tagger"), List.of(unique));
        UUID tag = UUID.fromString(library.get("/api/tags?q=" + unique).get("items").get(0).get("id").asText());

        library.post("/api/tags", "{\"name\": \"" + unique.toUpperCase() + "\"}", 409);
        JsonNode created = library.post("/api/tags", "{\"name\": \"Delta" + unique + "\", \"description\": \"d\"}", 201);
        library.put("/api/books/" + book + "/tags", "{\"names\": [\"" + unique + "\", \"Delta" + unique + "\"]}", 200);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/tags/" + tag)
                        .contentType("application/json").content("{\"name\": \"Delta" + unique + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TAG_EXISTS"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/tags/" + tag)
                        .contentType("application/json")
                        .content("{\"name\": \"Renamed" + unique + "\", \"description\": \"about it\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Renamed" + unique))
                .andExpect(jsonPath("$.description").value("about it")).andExpect(jsonPath("$.bookCount").value(1));
        assertThat(names(library.get("/api/books/" + book + "/tags"))).containsExactly("Delta" + unique,
                "Renamed" + unique);

        mvc.perform(delete("/api/tags/" + created.get("id").asText())).andExpect(status().isNoContent());
        mvc.perform(get("/api/tags/" + created.get("id").asText())).andExpect(status().isNotFound());
        assertThat(names(library.get("/api/books/" + book + "/tags"))).containsExactly("Renamed" + unique);
        assertThat(cardTags(book)).containsExactly(tag);
    }

    @Test
    void aModelTagTheOwnerRemovedIsNeverAssignedAgain() throws Exception {
        LibraryFixture library = library();
        String label = "model topic " + System.nanoTime();
        UUID book = library.upload("Model Tagged " + System.nanoTime(), List.of("Tagger"), List.of("Mine"));
        BookId id = new BookId(book);

        tagging.assignModelTags(id, List.of(new BookTagging.ModelTag(label, 0.83, null)));
        JsonNode tags = library.get("/api/books/" + book + "/tags");
        assertThat(names(tags)).containsExactlyInAnyOrder("Mine", label);
        JsonNode modelTag = null;
        for (JsonNode t : tags.get("tags")) {
            if (t.get("name").asText().equals(label)) {
                modelTag = t;
            }
        }
        assertThat(modelTag.get("source").asText()).isEqualTo("MODEL");
        assertThat(modelTag.get("confidence").asDouble()).isEqualTo(0.83);
        assertThat(library.get("/api/tags?q=model topic").get("items").get(0).get("origin").asText())
                .isEqualTo("MODEL");

        // keeping it in the list keeps its provenance
        library.put("/api/books/" + book + "/tags", "{\"names\": [\"Mine\", \"" + label + "\"]}", 200);
        assertThat(library.get("/api/books/" + book + "/tags").get("tags")).anyMatch(
                t -> t.get("name").asText().equals(label) && t.get("source").asText().equals("MODEL"));

        // removing it rejects it: the row stays, flagged
        library.put("/api/books/" + book + "/tags", "{\"names\": [\"Mine\"]}", 200);
        assertThat(names(library.get("/api/books/" + book + "/tags"))).containsExactly("Mine");
        assertThat(jdbc.sql("SELECT rejected_by_user FROM book_tag WHERE book_id = :id AND source = 'MODEL'")
                .param("id", book).query(Boolean.class).single()).isTrue();

        tagging.assignModelTags(id, List.of(new BookTagging.ModelTag(label, 0.99, null)));
        assertThat(names(library.get("/api/books/" + book + "/tags"))).containsExactly("Mine");
        assertThat(cardTags(book)).hasSize(1);

        // the owner may still add it themselves
        library.put("/api/books/" + book + "/tags", "{\"names\": [\"Mine\", \"" + label + "\"]}", 200);
        assertThat(library.get("/api/books/" + book + "/tags").get("tags")).anyMatch(
                t -> t.get("name").asText().equals(label) && t.get("source").asText().equals("USER"));
        assertThatThrownBy(() -> tagging.assignModelTags(new BookId(UUID.randomUUID()), List.of()))
                .isInstanceOf(com.personallibrary.shared.ApiException.class);
    }

    @Test
    void categoriesFormTwoLevelsAndKeepBooksWhenDeleted() throws Exception {
        LibraryFixture library = library();
        String suffix = " " + System.nanoTime();
        JsonNode science = library.post("/api/categories", "{\"name\": \"Science" + suffix + "\"}", 201);
        String scienceId = science.get("id").asText();
        JsonNode physics = library.post("/api/categories",
                "{\"name\": \"Physics\", \"parentId\": \"" + scienceId + "\"}", 201);
        String physicsId = physics.get("id").asText();

        library.post("/api/categories", "{\"name\": \"Optics\", \"parentId\": \"" + physicsId + "\"}", 400);
        library.post("/api/categories", "{\"name\": \"physics\", \"parentId\": \"" + scienceId + "\"}", 409);
        library.post("/api/categories", "{\"name\": \"science" + suffix + "\"}", 409);
        library.post("/api/categories", "{\"name\": \" \"}", 400);
        library.put("/api/categories/" + scienceId + "/parent", "{\"parentId\": \"" + physicsId + "\"}", 400);

        UUID book = library.upload("Categorised " + System.nanoTime(), List.of("Cat Author"), List.of());
        library.put("/api/books/" + book + "/categories", "{\"categoryIds\": [\"" + physicsId + "\"]}", 200);
        library.put("/api/books/" + book + "/categories", "{\"categoryIds\": [\"" + UUID.randomUUID() + "\"]}", 404);

        JsonNode assigned = library.get("/api/books/" + book + "/categories");
        assertThat(assigned.get("categories")).hasSize(1);
        assertThat(assigned.get("categories").get(0).get("source").asText()).isEqualTo("USER");
        assertThat(assigned.get("categories").get(0).get("parentId").asText()).isEqualTo(scienceId);

        // the parent counts the books of its subcategories
        JsonNode node = findNode(library.get("/api/categories").get("items"), scienceId);
        assertThat(node.get("bookCount").asInt()).isEqualTo(1);
        assertThat(node.get("children").get(0).get("bookCount").asInt()).isEqualTo(1);
        assertThat(cardCategories(book)).containsExactlyInAnyOrder(UUID.fromString(scienceId),
                UUID.fromString(physicsId));

        // moving the subcategory to the top level drops the old parent from the card
        library.put("/api/categories/" + physicsId + "/parent", "{\"parentId\": null}", 200);
        assertThat(cardCategories(book)).containsExactly(UUID.fromString(physicsId));
        library.put("/api/categories/" + physicsId + "/parent", "{\"parentId\": \"" + scienceId + "\"}", 200);
        assertThat(cardCategories(book)).hasSize(2);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                        "/api/categories/" + physicsId).contentType("application/json")
                        .content("{\"name\": \"Quantum\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Quantum"));

        mvc.perform(delete("/api/categories/" + scienceId)).andExpect(status().isNoContent());
        mvc.perform(get("/api/categories/" + physicsId)).andExpect(status().isNotFound());
        assertThat(library.get("/api/books/" + book + "/categories").get("categories")).isEmpty();
        assertThat(cardCategories(book)).isEmpty();
        mvc.perform(get("/api/books/" + book)).andExpect(status().isOk());
    }

    @Test
    void theDatabaseRefusesAThirdLevel() {
        UUID top = UUID.randomUUID();
        UUID sub = UUID.randomUUID();
        jdbc.sql("INSERT INTO category (id, parent_id, name) VALUES (:id, NULL, :name)").param("id", top)
                .param("name", "Top " + top).update();
        jdbc.sql("INSERT INTO category (id, parent_id, name) VALUES (:id, :parent, 'Sub')").param("id", sub)
                .param("parent", top).update();
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO category (id, parent_id, name) VALUES (:id, :parent, 'Deep')")
                .param("id", UUID.randomUUID()).param("parent", sub).update()).hasMessageContaining("two levels");
        assertThatThrownBy(() -> jdbc.sql("UPDATE category SET parent_id = :parent WHERE id = :id")
                .param("id", top).param("parent", sub).update()).hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    @Test
    void readingStateDefaultsAndPartialUpdates() throws Exception {
        LibraryFixture library = library();
        UUID book = library.upload("Reading " + System.nanoTime(), List.of("Reader"), List.of());

        JsonNode initial = library.get("/api/books/" + book + "/reading-state");
        assertThat(initial.get("favorite").asBoolean()).isFalse();
        assertThat(initial.get("readingStatus").asText()).isEqualTo("UNREAD");

        library.put("/api/books/" + book + "/reading-state", "{\"favorite\": true}", 200);
        JsonNode both = library.put("/api/books/" + book + "/reading-state", "{\"readingStatus\": \"READING\"}", 200);
        assertThat(both.get("favorite").asBoolean()).isTrue();
        assertThat(both.get("readingStatus").asText()).isEqualTo("READING");
        assertThat(jdbc.sql("SELECT favorite AND reading_status = 'READING' FROM book_card WHERE book_id = :id")
                .param("id", book).query(Boolean.class).single()).isTrue();

        library.put("/api/books/" + book + "/reading-state", "{\"readingStatus\": \"SOON\"}", 400);
        library.put("/api/books/00000000-0000-7000-8000-000000000000/reading-state", "{}", 404);
    }

    @Test
    void organisationSurvivesTheCardBeingRewritten() throws Exception {
        LibraryFixture library = library();
        UUID book = library.upload("Rewritten " + System.nanoTime(), List.of("Writer"), List.of("Keeps"));
        library.put("/api/books/" + book + "/reading-state", "{\"favorite\": true}", 200);
        library.patchBook(book, "{\"title\": \"Rewritten Title " + System.nanoTime() + "\"}");

        assertThat(cardTags(book)).hasSize(1);
        assertThat(jdbc.sql("SELECT favorite FROM book_card WHERE book_id = :id").param("id", book)
                .query(Boolean.class).single()).isTrue();
    }

    private List<UUID> cardCategories(UUID book) {
        return jdbc.sql("SELECT unnest(category_ids) FROM book_card WHERE book_id = :id").param("id", book)
                .query(UUID.class).list();
    }

    private static JsonNode findNode(JsonNode nodes, String id) {
        for (JsonNode n : nodes) {
            if (n.get("id").asText().equals(id)) {
                return n;
            }
        }
        throw new AssertionError("no node " + id);
    }
}
