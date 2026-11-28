package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
    @Autowired
    CategoryService categories;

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

    private JsonNode addTag(LibraryFixture library, UUID book, String name) throws Exception {
        return library.post("/api/books/" + book + "/tags", "{\"name\": \"" + name + "\"}", 200);
    }

    private static UUID tagId(JsonNode tags, String name) {
        for (JsonNode t : tags.get("tags")) {
            if (t.get("name").asText().equals(name)) {
                return UUID.fromString(t.get("id").asText());
            }
        }
        throw new AssertionError("no tag " + name + " in " + tags);
    }

    @Test
    void ownerTagsAreAddedRemovedAndShareOneVocabulary() throws Exception {
        LibraryFixture library = library();
        String alpha = "Alpha Tag " + System.nanoTime();
        UUID first = library.upload("Tagged One " + System.nanoTime(), List.of("Tagger"), List.of(alpha, alpha.toLowerCase()));
        UUID second = library.upload("Tagged Two " + System.nanoTime(), List.of("Tagger"), List.of());

        JsonNode tags = library.get("/api/books/" + first + "/tags");
        assertThat(names(tags)).containsExactly(alpha);
        assertThat(tags.get("tags").get(0).get("source").asText()).isEqualTo("USER");

        addTag(library, second, alpha.toUpperCase());
        JsonNode both = addTag(library, second, "Beta Tag " + alpha);
        assertThat(names(both)).containsExactly(alpha, "Beta Tag " + alpha);
        assertThat(addTag(library, second, "beta tag " + alpha).get("tags")).hasSize(2);

        JsonNode vocabulary = library.get("/api/tags?q=" + alpha);
        assertThat(vocabulary.get("items")).hasSize(2);
        assertThat(vocabulary.get("items").get(0).get("bookCount").asInt()).isEqualTo(2);
        assertThat(vocabulary.get("items").get(0).get("origin").asText()).isEqualTo("USER");

        UUID beta = tagId(both, "Beta Tag " + alpha);
        UUID alphaId = tagId(both, alpha);
        library.delete("/api/books/" + second + "/tags/" + beta, 200);
        assertThat(names(library.get("/api/books/" + second + "/tags"))).containsExactly(alpha);
        assertThat(cardTags(second)).containsExactly(alphaId);
        library.delete("/api/books/" + second + "/tags/" + alphaId, 200);
        assertThat(cardTags(second)).isEmpty();
        // removing a tag the book does not show is a no-op, not an error
        library.delete("/api/books/" + second + "/tags/" + alphaId, 200);
        assertThat(library.get("/api/books/" + first + "/tags").get("tags")).hasSize(1);

        library.post("/api/books/" + first + "/tags", "{\"name\": \"" + "x".repeat(65) + "\"}", 400);
        library.post("/api/books/00000000-0000-7000-8000-000000000000/tags", "{\"name\": \"x\"}", 404);
    }

    @Test
    void theTagsOfABookAreCappedAndEveryBodyIsValidated() throws Exception {
        LibraryFixture library = library();
        UUID book = library.upload("Capped " + System.nanoTime(), List.of("Tagger"), List.of());
        String unique = "cap" + System.nanoTime();
        for (int i = 0; i < BookTagging.TAGS_MAX; i++) {
            addTag(library, book, unique + " " + i);
        }
        library.post("/api/books/" + book + "/tags", "{\"name\": \"one too many " + unique + "\"}", 400);
        addTag(library, book, unique + " 0"); // a tag it shows already is no new tag

        // empty, null and incomplete bodies are client errors, never a server error
        for (String body : new String[] {"{}", "{\"name\": null}", "{\"name\": \" \"}", "{\"name\": \"\\u0000\"}", "null", ""}) {
            mvc.perform(post("/api/books/" + book + "/tags").contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/tags").contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/tags").contentType("application/json").content("")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/categories").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/categories").contentType("application/json").content("null"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/tags/" + UUID.randomUUID()).contentType("application/json").content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/categories/" + UUID.randomUUID() + "/shift").contentType("application/json")
                .content("{}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/books/" + book + "/reading-state").contentType("application/json").content("")
                ).andExpect(status().isBadRequest());
        // the bulk list endpoints do not exist any more
        mvc.perform(put("/api/books/" + book + "/tags").contentType("application/json").content("{\"names\": []}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(put("/api/books/" + book + "/categories").contentType("application/json")
                .content("{\"categoryIds\": []}")).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void tagNamesAreNormalisedLikeAuthorNames() throws Exception {
        LibraryFixture library = library();
        String base = "Cafe" + System.nanoTime();
        UUID book = library.upload("Normal " + System.nanoTime(), List.of("Tagger"), List.of());
        addTag(library, book, base + " \u00e9"); // precomposed e acute
        addTag(library, book, base + " e\u0301"); // decomposed
        addTag(library, book, base.toUpperCase() + " E");
        addTag(library, book, "\uff43\uff41\uff46\uff45" + base.substring(4) + " \u00e9"); // full-width "cafe"
        JsonNode tags = library.get("/api/books/" + book + "/tags");
        assertThat(tags.get("tags")).hasSize(1);
        assertThat(tags.get("tags").get(0).get("name").asText()).isEqualTo(base + " \u00e9"); // NFC display
        // symbols stay: they distinguish tags
        addTag(library, book, "c++");
        addTag(library, book, "C#");
        addTag(library, book, "c");
        assertThat(library.get("/api/books/" + book + "/tags").get("tags")).hasSize(4);
        // marks of other scripts are not folded away
        assertThat(Tag.normalize("\u0939\u093f\u0928\u094d\u0926\u0940")).isEqualTo("\u0939\u093f\u0928\u094d\u0926\u0940");
        assertThat(Tag.normalize("\u0939\u093f\u0928\u094d\u0926\u0940")).isNotEqualTo(Tag.normalize("\u0939\u0928\u0926"));
    }

    @Test
    void renameDescribeAndDeleteTags() throws Exception {
        LibraryFixture library = library();
        String unique = "Gamma" + System.nanoTime();
        UUID book = library.upload("Tag Admin " + System.nanoTime(), List.of("Tagger"), List.of(unique));
        UUID tag = UUID.fromString(library.get("/api/tags?q=" + unique).get("items").get(0).get("id").asText());

        library.post("/api/tags", "{\"name\": \"" + unique.toUpperCase() + "\"}", 409);
        JsonNode created = library.post("/api/tags", "{\"name\": \"Delta" + unique + "\", \"description\": \"d\"}", 201);
        addTag(library, book, "Delta" + unique);

        mvc.perform(patch("/api/tags/" + tag).contentType("application/json")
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
    void renamingOntoAnExistingNameMergesTheTags() throws Exception {
        LibraryFixture library = library();
        String unique = "Merge" + System.nanoTime();
        UUID one = library.upload("Merge One " + System.nanoTime(), List.of("Tagger"), List.of(unique + " old"));
        UUID two = library.upload("Merge Two " + System.nanoTime(), List.of("Tagger"), List.of(unique + " new"));
        UUID both = library.upload("Merge Both " + System.nanoTime(), List.of("Tagger"), List.of(unique + " old", unique + " new"));
        UUID modelOnly = library.upload("Merge Model " + System.nanoTime(), List.of("Tagger"), List.of());
        UUID oldTag = tagId(library.get("/api/books/" + one + "/tags"), unique + " old");
        UUID newTag = tagId(library.get("/api/books/" + two + "/tags"), unique + " new");
        // a model tag the owner rejected on one book, and the survivor assigned by the model on another
        tagging.assignModelTags(new BookId(modelOnly), List.of(new BookTagging.ModelTag(unique + " old", 0.4, null)));
        library.delete("/api/books/" + modelOnly + "/tags/" + oldTag, 200);

        mvc.perform(patch("/api/tags/" + oldTag).contentType("application/json")
                        .content("{\"name\": \"" + (unique + " NEW").toUpperCase() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(newTag.toString()))
                .andExpect(jsonPath("$.name").value(unique + " new")).andExpect(jsonPath("$.bookCount").value(3));
        mvc.perform(get("/api/tags/" + oldTag)).andExpect(status().isNotFound());
        assertThat(names(library.get("/api/books/" + one + "/tags"))).containsExactly(unique + " new");
        assertThat(names(library.get("/api/books/" + both + "/tags"))).containsExactly(unique + " new");
        assertThat(cardTags(both)).containsExactly(newTag);
        // the rejection moved with the tag: the model cannot bring it back
        JsonNode rejected = library.get("/api/books/" + modelOnly + "/tags");
        assertThat(rejected.get("tags")).isEmpty();
        assertThat(rejected.get("rejected").get(0).get("id").asText()).isEqualTo(newTag.toString());
        tagging.assignModelTags(new BookId(modelOnly), List.of(new BookTagging.ModelTag(unique + " new", 0.9, null)));
        assertThat(library.get("/api/books/" + modelOnly + "/tags").get("tags")).isEmpty();
    }

    @Test
    void aModelTagTheOwnerRemovedIsNeverAssignedAgainUntilRestored() throws Exception {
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
        assertThat(library.get("/api/tags?q=model topic " + label.substring(12)).get("items").get(0).get("origin")
                .asText()).isEqualTo("MODEL");
        UUID modelTagId = UUID.fromString(modelTag.get("id").asText());

        // the owner adding a tag the model assigned makes it the owner's; the model row stays untouched
        addTag(library, book, label);
        assertThat(library.get("/api/books/" + book + "/tags").get("tags")).anyMatch(
                t -> t.get("name").asText().equals(label) && t.get("source").asText().equals("USER"));
        assertThat(jdbc.sql("SELECT count(*) FROM book_tag WHERE book_id = :id AND tag_id = :t").param("id", book)
                .param("t", modelTagId).query(Long.class).single()).isEqualTo(2);

        // removing it rejects it: the row stays, flagged, and the book lists it as rejected
        JsonNode removed = library.delete("/api/books/" + book + "/tags/" + modelTagId, 200);
        assertThat(names(removed)).containsExactly("Mine");
        assertThat(removed.get("rejected")).hasSize(1);
        assertThat(jdbc.sql("SELECT rejected_by_user FROM book_tag WHERE book_id = :id AND source = 'MODEL'")
                .param("id", book).query(Boolean.class).single()).isTrue();

        tagging.assignModelTags(id, List.of(new BookTagging.ModelTag(label, 0.99, null)));
        assertThat(names(library.get("/api/books/" + book + "/tags"))).containsExactly("Mine");
        assertThat(cardTags(book)).hasSize(1);

        // the owner can restore it: shown again, still MODEL, 0.83
        JsonNode restored = library.post("/api/books/" + book + "/tags/" + modelTagId + "/restore", "", 200);
        assertThat(names(restored)).containsExactlyInAnyOrder("Mine", label);
        assertThat(restored.get("rejected")).isEmpty();
        assertThat(restored.get("tags")).anyMatch(
                t -> t.get("name").asText().equals(label) && t.get("source").asText().equals("MODEL"));
        assertThat(cardTags(book)).hasSize(2);

        // or add it as their own tag after removing it
        library.delete("/api/books/" + book + "/tags/" + modelTagId, 200);
        assertThat(addTag(library, book, label).get("tags")).anyMatch(
                t -> t.get("name").asText().equals(label) && t.get("source").asText().equals("USER"));
        assertThatThrownBy(() -> tagging.assignModelTags(new BookId(UUID.randomUUID()), List.of()))
                .isInstanceOf(com.personallibrary.shared.ApiException.class);
    }

    @Test
    void aClientWorkingFromAnOutOfDateListCannotUndoOtherChanges() throws Exception {
        LibraryFixture library = library();
        String unique = "stale" + System.nanoTime();
        UUID book = library.upload("Stale " + System.nanoTime(), List.of("Tagger"), List.of(unique + " a"));
        // client one loaded [a] and shows it
        JsonNode loaded = library.get("/api/books/" + book + "/tags");
        UUID a = tagId(loaded, unique + " a");

        // meanwhile the model assigns b, another session adds c, and the owner rejects the model's d
        tagging.assignModelTags(new BookId(book), List.of(new BookTagging.ModelTag(unique + " b", 0.7, null),
                new BookTagging.ModelTag(unique + " d", 0.6, null)));
        addTag(library, book, unique + " c");
        UUID d = tagId(library.get("/api/books/" + book + "/tags"), unique + " d");
        library.delete("/api/books/" + book + "/tags/" + d, 200);

        // client one, still holding [a], adds e and removes a: nothing else is touched
        addTag(library, book, unique + " e");
        JsonNode result = library.delete("/api/books/" + book + "/tags/" + a, 200);
        assertThat(names(result)).containsExactlyInAnyOrder(unique + " b", unique + " c", unique + " e");
        assertThat(result.get("rejected")).hasSize(1);
        assertThat(cardTags(book)).hasSize(3);
    }

    @Test
    void concurrentTagAndCategoryWritesOnOneBookNeverFail() throws Exception {
        LibraryFixture library = library();
        UUID book = library.upload("Concurrent Org " + System.nanoTime(), List.of("Tagger"), List.of());
        String unique = "conc" + System.nanoTime();
        JsonNode top = library.post("/api/categories", "{\"name\": \"Conc " + unique + "\"}", 201);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    try {
                        // every thread adds a tag all of them share and one of its own, and assigns the same category
                        library.post("/api/books/" + book + "/tags", "{\"name\": \"shared " + unique + "\"}", 200);
                        library.post("/api/books/" + book + "/tags", "{\"name\": \"own " + unique + n + "\"}", 200);
                        library.put("/api/books/" + book + "/categories/" + top.get("id").asText(), "", 200);
                        library.put("/api/books/" + book + "/reading-state", "{\"favorite\": " + (n % 2 == 0) + "}", 200);
                        return null;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(library.get("/api/books/" + book + "/tags").get("tags")).hasSize(threads + 1);
        assertThat(cardTags(book)).hasSize(threads + 1);
        assertThat(library.get("/api/books/" + book + "/categories").get("categories")).hasSize(1);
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
        library.put("/api/books/" + book + "/categories/" + physicsId, "", 200);
        library.put("/api/books/" + book + "/categories/" + UUID.randomUUID(), "", 404);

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

        mvc.perform(patch("/api/categories/" + physicsId).contentType("application/json")
                        .content("{\"name\": \"Quantum\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Quantum"));

        mvc.perform(delete("/api/categories/" + scienceId)).andExpect(status().isNoContent());
        mvc.perform(get("/api/categories/" + physicsId)).andExpect(status().isNotFound());
        assertThat(library.get("/api/books/" + book + "/categories").get("categories")).isEmpty();
        assertThat(cardCategories(book)).isEmpty();
        mvc.perform(get("/api/books/" + book)).andExpect(status().isOk());
    }

    @Test
    void anOwnerCategoryIsDeletedAndAModelCategoryIsRememberedAsRejected() throws Exception {
        LibraryFixture library = library();
        String suffix = " " + System.nanoTime();
        UUID mine = UUID.fromString(library.post("/api/categories", "{\"name\": \"Mine" + suffix + "\"}", 201)
                .get("id").asText());
        UUID theirs = UUID.fromString(library.post("/api/categories", "{\"name\": \"Theirs" + suffix + "\"}", 201)
                .get("id").asText());
        UUID other = UUID.fromString(library.post("/api/categories", "{\"name\": \"Other" + suffix + "\"}", 201)
                .get("id").asText());
        UUID book = library.upload("Model Categorised " + System.nanoTime(), List.of("Cat Author"), List.of());
        BookId id = new BookId(book);

        library.put("/api/books/" + book + "/categories/" + mine, "", 200);
        categories.assignModelCategories(id, List.of(new CategoryService.ModelCategory(theirs, 0.8, null),
                new CategoryService.ModelCategory(mine, 0.9, null), new CategoryService.ModelCategory(UUID.randomUUID(), 0.5, null)));
        JsonNode state = library.get("/api/books/" + book + "/categories");
        assertThat(state.get("categories")).hasSize(2);
        for (JsonNode c : state.get("categories")) {
            // the owner's assignment is not overridden by the model's proposal
            assertThat(c.get("source").asText()).isEqualTo(c.get("id").asText().equals(mine.toString()) ? "USER" : "MODEL");
        }
        assertThat(cardCategories(book)).containsExactlyInAnyOrder(mine, theirs);

        // unassigning: the owner row is gone, the model row stays as a rejection and leaves the facets
        library.delete("/api/books/" + book + "/categories/" + mine, 200);
        JsonNode afterOwn = library.delete("/api/books/" + book + "/categories/" + theirs, 200);
        assertThat(afterOwn.get("categories")).isEmpty();
        assertThat(afterOwn.get("rejected")).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM book_category WHERE book_id = :id").param("id", book)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(cardCategories(book)).isEmpty();
        assertThat(findNode(library.get("/api/categories").get("items"), theirs.toString()).get("bookCount").asInt())
                .isZero();

        // the model cannot bring it back; a category the owner never saw is assigned
        categories.assignModelCategories(id, List.of(new CategoryService.ModelCategory(theirs, 0.99, null),
                new CategoryService.ModelCategory(other, 0.4, null)));
        assertThat(cardCategories(book)).containsExactly(other);
        assertThat(library.get("/api/books/" + book + "/categories").get("rejected")).hasSize(1);

        // the owner restores it: MODEL provenance, 0.8, in the facets and the counts again
        JsonNode restored = library.post("/api/books/" + book + "/categories/" + theirs + "/restore", "", 200);
        assertThat(restored.get("rejected")).isEmpty();
        assertThat(restored.get("categories")).anyMatch(c -> c.get("id").asText().equals(theirs.toString())
                && c.get("source").asText().equals("MODEL") && c.get("confidence").asDouble() == 0.8);
        assertThat(cardCategories(book)).containsExactlyInAnyOrder(theirs, other);
        assertThat(library.get("/api/books?category=" + theirs).get("items")).hasSize(1);
        // restoring what is not rejected changes nothing
        library.post("/api/books/" + book + "/categories/" + other + "/restore", "", 200);

        // assigning a rejected category as the owner takes it over
        library.delete("/api/books/" + book + "/categories/" + theirs, 200);
        JsonNode owned = library.put("/api/books/" + book + "/categories/" + theirs, "", 200);
        assertThat(owned.get("categories")).anyMatch(c -> c.get("id").asText().equals(theirs.toString())
                && c.get("source").asText().equals("USER"));
        assertThat(owned.get("rejected")).isEmpty();
    }

    @Test
    void categoryPositionsMoveUpAndDownAndNewParentsAppendAtTheEnd() throws Exception {
        LibraryFixture library = library();
        String suffix = " " + System.nanoTime();
        UUID parent = UUID.fromString(library.post("/api/categories", "{\"name\": \"Ordered" + suffix + "\"}", 201)
                .get("id").asText());
        UUID a = child(library, parent, "A");
        UUID b = child(library, parent, "B");
        UUID c = child(library, parent, "C");
        assertThat(childNames(library, parent)).containsExactly("A", "B", "C");

        library.post("/api/categories/" + c + "/shift", "{\"direction\": \"UP\"}", 200);
        assertThat(childNames(library, parent)).containsExactly("A", "C", "B");
        library.post("/api/categories/" + a + "/shift", "{\"direction\": \"DOWN\"}", 200);
        assertThat(childNames(library, parent)).containsExactly("C", "A", "B");
        library.post("/api/categories/" + c + "/shift", "{\"direction\": \"UP\"}", 200); // already first
        library.post("/api/categories/" + b + "/shift", "{\"direction\": \"DOWN\"}", 200); // already last
        assertThat(childNames(library, parent)).containsExactly("C", "A", "B");
        library.post("/api/categories/" + c + "/shift", "{\"direction\": \"SIDEWAYS\"}", 400);

        // equal positions are repaired by the first move
        jdbc.sql("UPDATE category SET ordinal = 0 WHERE parent_id = :p").param("p", parent).update();
        library.post("/api/categories/" + b + "/shift", "{\"direction\": \"UP\"}", 200);
        assertThat(jdbc.sql("SELECT count(DISTINCT ordinal) FROM category WHERE parent_id = :p").param("p", parent)
                .query(Long.class).single()).isEqualTo(3);

        // moving to another parent appends at the end of the new siblings
        UUID otherParent = UUID.fromString(library.post("/api/categories", "{\"name\": \"Other" + suffix + "\"}", 201)
                .get("id").asText());
        UUID x = child(library, otherParent, "X");
        UUID y = child(library, otherParent, "Y");
        library.put("/api/categories/" + a + "/parent", "{\"parentId\": \"" + otherParent + "\"}", 200);
        assertThat(childNames(library, otherParent)).containsExactly("X", "Y", "A");
        assertThat(jdbc.sql("SELECT ordinal FROM category WHERE id = :id").param("id", a).query(Integer.class).single())
                .isGreaterThan(jdbc.sql("SELECT ordinal FROM category WHERE id = :id").param("id", y)
                        .query(Integer.class).single());

        // a negative position is refused
        mvc.perform(patch("/api/categories/" + x).contentType("application/json").content("{\"ordinal\": -1}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CATEGORY_INVALID"));
        mvc.perform(patch("/api/categories/" + x).contentType("application/json").content("{\"ordinal\": 7}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ordinal").value(7));
    }

    private UUID child(LibraryFixture library, UUID parent, String name) throws Exception {
        return UUID.fromString(library.post("/api/categories",
                "{\"name\": \"" + name + "\", \"parentId\": \"" + parent + "\"}", 201).get("id").asText());
    }

    private List<String> childNames(LibraryFixture library, UUID parent) throws Exception {
        List<String> names = new ArrayList<>();
        findNode(library.get("/api/categories").get("items"), parent.toString()).get("children")
                .forEach(n -> names.add(n.get("name").asText()));
        return names;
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
