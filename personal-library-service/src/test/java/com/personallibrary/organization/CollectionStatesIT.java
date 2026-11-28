package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

/**
 * What a saved smart collection holds when its references are gone or its criteria cannot be read: nothing, visibly,
 * until repaired; and how it is repaired. Also the membership predicate and the request rules of the collection API.
 */
@AutoConfigureMockMvc
class CollectionStatesIT extends AbstractIntegrationTest {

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

    private static String unique() {
        return String.valueOf(System.nanoTime());
    }

    private UUID tag(LibraryFixture lib, String name) throws Exception {
        return UUID.fromString(lib.post("/api/tags", "{\"name\": \"" + name + "\"}", 201).get("id").asText());
    }

    private String smart(LibraryFixture lib, String name, String criteria) throws Exception {
        return lib.post("/api/collections", "{\"name\": \"" + name + "\", \"kind\": \"SMART\", \"criteria\": "
                + criteria + "}", 201).get("id").asText();
    }

    @Test
    void aSmartCollectionWhoseOnlyCriterionWasDeletedHoldsNothingInsteadOfEverything() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID gone = tag(lib, "gone" + u);
        lib.upload("Tagged " + u, List.of("Writer " + u), List.of("gone" + u));
        lib.upload("Other " + u, List.of("Writer " + u), List.of());
        String id = smart(lib, "Only " + u, "{\"tagIds\": [\"" + gone + "\"]}");
        assertThat(lib.get("/api/collections/" + id).get("bookCount").asLong()).isEqualTo(1);

        lib.delete("/api/tags/" + gone, 204);
        JsonNode view = lib.get("/api/collections/" + id);
        assertThat(view.get("state").asText()).isEqualTo("NEEDS_ATTENTION");
        assertThat(view.get("bookCount").asLong()).isZero();
        assertThat(view.get("dangling").get("tagIds")).extracting(JsonNode::asText).containsExactly(gone.toString());
        assertThat(lib.get("/api/collections/" + id + "/books").get("items")).isEmpty();
        assertThat(membership.bookIds(UUID.fromString(id))).isEmpty();
        assertThat(membership.count(UUID.fromString(id))).isZero();
        assertThat(membership.status(UUID.fromString(id)).state()).isEqualTo(CollectionState.NEEDS_ATTENTION);
        // listed with the same state and count
        JsonNode listed = null;
        for (JsonNode c : lib.get("/api/collections").get("items")) {
            if (c.get("id").asText().equals(id)) {
                listed = c;
            }
        }
        assertThat(listed).isNotNull();
        assertThat(listed.get("state").asText()).isEqualTo("NEEDS_ATTENTION");
        assertThat(listed.get("bookCount").asLong()).isZero();
    }

    @Test
    void withTwoCriteriaOneGoneStillMeansNeedsAttentionAndRepairNeedsEveryFix() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID keep = tag(lib, "keep" + u);
        UUID gone = tag(lib, "gone" + u);
        UUID replacement = tag(lib, "repl" + u);
        lib.upload("Held " + u, List.of("Writer " + u), List.of("keep" + u, "gone" + u, "repl" + u));
        String id = smart(lib, "Two " + u, "{\"tagIds\": [\"" + keep + "\", \"" + gone + "\"]}");
        lib.delete("/api/tags/" + gone, 204);
        assertThat(lib.get("/api/collections/" + id).get("bookCount").asLong()).isZero();

        // a repair that still names the deleted tag is refused and says which id
        JsonNode refused = lib.patchJson("/api/collections/" + id,
                "{\"criteria\": {\"tagIds\": [\"" + keep + "\", \"" + gone + "\"]}}", 400);
        assertThat(refused.get("code").asText()).isEqualTo("CRITERIA_REFERENCE_UNKNOWN");
        assertThat(refused.get("tagIds")).extracting(JsonNode::asText).containsExactly(gone.toString());

        // replacing the deleted tag repairs it
        lib.patchJson("/api/collections/" + id, "{\"criteria\": {\"tagIds\": [\"" + keep + "\", \"" + replacement
                + "\"]}}", 200);
        JsonNode fixed = lib.get("/api/collections/" + id);
        assertThat(fixed.get("state").asText()).isEqualTo("OK");
        assertThat(fixed.get("bookCount").asLong()).isEqualTo(1);

        // removing the criterion is a repair too
        UUID gone2 = tag(lib, "gonetoo" + u);
        String second = smart(lib, "Two b " + u, "{\"tagIds\": [\"" + keep + "\", \"" + gone2 + "\"]}");
        lib.delete("/api/tags/" + gone2, 204);
        lib.patchJson("/api/collections/" + second, "{\"criteria\": {\"tagIds\": [\"" + keep + "\"]}}", 200);
        assertThat(lib.get("/api/collections/" + second).get("state").asText()).isEqualTo("OK");
    }

    @Test
    void creatingOrChangingCriteriaWithUnknownIdsOrNothingToFilterIsRefused() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID unknown = UUID.randomUUID();
        JsonNode refused = lib.post("/api/collections", "{\"name\": \"Unknown " + u
                + "\", \"kind\": \"SMART\", \"criteria\": {\"tagIds\": [\"" + unknown + "\"]}}", 400);
        assertThat(refused.get("code").asText()).isEqualTo("CRITERIA_REFERENCE_UNKNOWN");
        assertThat(refused.get("tagIds")).extracting(JsonNode::asText).containsExactly(unknown.toString());
        lib.post("/api/collections", "{\"name\": \"Author " + u + "\", \"kind\": \"SMART\", \"criteria\":"
                + " {\"authorIds\": [\"" + unknown + "\"]}}", 400);
        lib.post("/api/collections", "{\"name\": \"Category " + u + "\", \"kind\": \"SMART\", \"criteria\":"
                + " {\"categoryIds\": [\"" + unknown + "\"]}}", 400);
        lib.get("/api/collections"); // nothing half-created
        assertThat(jdbc.sql("SELECT count(*) FROM collection WHERE name LIKE :n").param("n", "%" + u).query(Long.class)
                .single()).isZero();

        String id = smart(lib, "Fine " + u, "{\"text\": \"fine " + u + "\"}");
        lib.patchJson("/api/collections/" + id, "{\"criteria\": {}}", 400);
        lib.patchJson("/api/collections/" + id, "{\"criteria\": {\"tagIds\": [\"" + unknown + "\"]}}", 400);
    }

    @Test
    void mergingATagMakesSavedCriteriaFollowTheSurvivor() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID a = tag(lib, "alpha" + u);
        UUID b = tag(lib, "beta" + u);
        UUID book = lib.upload("Merged " + u, List.of("Writer " + u), List.of("alpha" + u));
        String single = smart(lib, "On A " + u, "{\"tagIds\": [\"" + a + "\"]}");
        String both = smart(lib, "On both " + u, "{\"tagIds\": [\"" + a + "\", \"" + b + "\"]}");

        JsonNode merged = lib.patchTag(a, "{\"name\": \"BETA" + u + "\"}");
        assertThat(merged.get("id").asText()).isEqualTo(b.toString());

        JsonNode onA = lib.get("/api/collections/" + single);
        assertThat(onA.get("state").asText()).isEqualTo("OK");
        assertThat(onA.get("criteria").get("tagIds")).extracting(JsonNode::asText).containsExactly(b.toString());
        assertThat(onA.get("bookCount").asLong()).isEqualTo(1);
        assertThat(membership.bookIds(UUID.fromString(single))).containsExactly(book);
        JsonNode onBoth = lib.get("/api/collections/" + both);
        assertThat(onBoth.get("criteria").get("tagIds")).extracting(JsonNode::asText).containsExactly(b.toString());
        assertThat(onBoth.get("state").asText()).isEqualTo("OK");
    }

    @Test
    void anUnreadableRowDoesNotBreakTheApiAndCanBeRenamedRepairedOrDeleted() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID book = lib.upload("Readable " + u, List.of("Writer " + u), List.of());
        String healthy = smart(lib, "Healthy " + u, "{\"text\": \"Readable " + u + "\"}");
        String newer = smart(lib, "Newer " + u, "{\"text\": \"x" + u + "\"}");
        String invalid = smart(lib, "Invalid " + u, "{\"text\": \"y" + u + "\"}");
        jdbc.sql("UPDATE collection SET criteria = CAST(:c AS jsonb) WHERE id = :id")
                .param("c", "{\"version\": 2, \"text\": \"future\"}").param("id", UUID.fromString(newer)).update();
        jdbc.sql("UPDATE collection SET criteria = CAST(:c AS jsonb) WHERE id = :id")
                .param("c", "{\"version\": 1, \"yearFrom\": 2000, \"yearTo\": 1990}")
                .param("id", UUID.fromString(invalid)).update();

        // the list, the healthy collection and the unreadable ones all load
        Map<String, JsonNode> byId = new HashMap<>();
        lib.get("/api/collections").get("items").forEach(c -> byId.put(c.get("id").asText(), c));
        assertThat(byId.get(healthy).get("state").asText()).isEqualTo("OK");
        assertThat(byId.get(healthy).get("bookCount").asLong()).isEqualTo(1);
        for (String id : List.of(newer, invalid)) {
            JsonNode c = byId.get(id);
            assertThat(c.get("state").asText()).isEqualTo("UNREADABLE");
            assertThat(c.get("bookCount").asLong()).isZero();
            assertThat(c.get("criteria").isNull()).isTrue();
            assertThat(c.get("problem").asText()).isNotBlank();
            assertThat(json.readTree(c.get("rawCriteria").asText()).has("version")).isTrue();
            assertThat(lib.get("/api/collections/" + id + "/books").get("items")).isEmpty();
            assertThat(membership.bookIds(UUID.fromString(id))).isEmpty();
        }
        assertThat(byId.get(newer).get("problem").asText()).contains("version");
        assertThat(membership.bookIds(UUID.fromString(healthy))).containsExactly(book);

        // rename keeps the stored JSON as it was
        lib.patchJson("/api/collections/" + newer, "{\"name\": \"Renamed " + u + "\"}", 200);
        String stored = jdbc.sql("SELECT criteria::text FROM collection WHERE id = :id")
                .param("id", UUID.fromString(newer)).query(String.class).single();
        assertThat(json.readTree(stored).get("version").asInt()).isEqualTo(2);
        assertThat(lib.get("/api/collections/" + newer).get("name").asText()).isEqualTo("Renamed " + u);

        // replace the criteria: readable again
        lib.patchJson("/api/collections/" + newer, "{\"criteria\": {\"text\": \"Readable " + u + "\"}}", 200);
        JsonNode repaired = lib.get("/api/collections/" + newer);
        assertThat(repaired.get("state").asText()).isEqualTo("OK");
        assertThat(repaired.get("rawCriteria").isNull()).isTrue();
        assertThat(repaired.get("bookCount").asLong()).isEqualTo(1);

        // delete the other
        lib.delete("/api/collections/" + invalid, 204);
        mvc.perform(get("/api/collections/" + invalid)).andExpect(status().isNotFound());
    }

    @Test
    void thePredicateSelectsExactlyTheBooksOfThePageAndComposesWithOtherParameters() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID a = lib.upload("Pred A " + u, List.of("Writer " + u), List.of());
        UUID b = lib.upload("Pred B " + u, List.of("Writer " + u), List.of());
        lib.upload("Pred C " + u, List.of("Other " + u), List.of());
        String manual = lib.post("/api/collections", "{\"name\": \"Manual " + u + "\", \"kind\": \"MANUAL\"}", 201)
                .get("id").asText();
        lib.put("/api/collections/" + manual + "/books/" + b, "", 200);
        lib.put("/api/collections/" + manual + "/books/" + a, "", 200);
        String smart = smart(lib, "Smart " + u, "{\"text\": \"Pred " + u + "\"}");
        UUID gone = tag(lib, "gone" + u);
        String attention = smart(lib, "Attention " + u, "{\"tagIds\": [\"" + gone + "\"]}");
        lib.delete("/api/tags/" + gone, 204);

        for (String id : List.of(manual, smart, attention)) {
            CollectionMembership.Predicate p = membership.predicate(UUID.fromString(id), "x.book_id", "scope_");
            List<UUID> viaSql = jdbc.sql("SELECT x.book_id FROM book_card x WHERE " + p.sql()).params(p.params())
                    .query(UUID.class).list();
            List<UUID> viaPage = new java.util.ArrayList<>();
            lib.get("/api/collections/" + id + "/books?limit=1").get("items")
                    .forEach(i -> viaPage.add(UUID.fromString(i.get("id").asText())));
            String cursor = lib.get("/api/collections/" + id + "/books?limit=1").get("nextCursor").asText("");
            while (!cursor.isEmpty()) {
                JsonNode next = lib.get("/api/collections/" + id + "/books?limit=1&cursor=" + cursor);
                next.get("items").forEach(i -> viaPage.add(UUID.fromString(i.get("id").asText())));
                cursor = next.get("nextCursor").asText("");
            }
            assertThat(viaSql).containsExactlyInAnyOrderElementsOf(membership.bookIds(UUID.fromString(id)));
            assertThat(viaSql).containsExactlyInAnyOrderElementsOf(viaPage);
        }
        assertThat(membership.predicate(UUID.fromString(attention), "x.book_id", "s_").sql()).isEqualTo("FALSE");
        // two predicates in one statement with different prefixes
        CollectionMembership.Predicate first = membership.predicate(UUID.fromString(smart), "x.book_id", "one_");
        CollectionMembership.Predicate second = membership.predicate(UUID.fromString(manual), "x.book_id", "two_");
        Map<String, Object> params = new HashMap<>(first.params());
        params.putAll(second.params());
        List<UUID> both = jdbc.sql("SELECT x.book_id FROM book_card x WHERE " + first.sql() + " AND " + second.sql())
                .params(params).query(UUID.class).list();
        assertThat(both).containsExactlyInAnyOrder(a, b);
    }

    @Test
    void aPositionMustBeAnInteger() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID book = lib.upload("Strict " + u, List.of("Writer " + u), List.of());
        String id = lib.post("/api/collections", "{\"name\": \"Strict " + u + "\", \"kind\": \"MANUAL\"}", 201)
                .get("id").asText();
        mvc.perform(put("/api/collections/" + id + "/books/" + book).contentType(MediaType.APPLICATION_JSON)
                .content("{\"position\": 1.5}")).andExpect(status().isBadRequest());
    }

    @Test
    void changesCarryAnEtagAndAStaleOneIsRefused() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        String id = lib.post("/api/collections", "{\"name\": \"Versioned " + u + "\", \"kind\": \"MANUAL\"}", 201)
                .get("id").asText();
        String etag = mvc.perform(get("/api/collections/" + id)).andExpect(status().isOk())
                .andExpect(header().exists("ETag")).andReturn().getResponse().getHeader("ETag");
        mvc.perform(patch("/api/collections/" + id).header("If-Match", etag).contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\": \"first\"}")).andExpect(status().isOk());
        mvc.perform(patch("/api/collections/" + id).header("If-Match", etag).contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\": \"second\"}")).andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("COLLECTION_VERSION_CONFLICT"));
        assertThat(lib.get("/api/collections/" + id).get("description").asText()).isEqualTo("first");
        mvc.perform(patch("/api/collections/" + id).header("If-Match", "\"abc\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\": \"x\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void theEtagChangesWhenOnlyTheCountMovesSoACachedCountIsNotRevalidated() throws Exception {
        LibraryFixture lib = library();
        String u = unique();
        UUID book = lib.upload("Counted " + u, List.of("Writer " + u), List.of());
        String id = smart(lib, "Counting " + u, "{\"text\": \"Counted " + u + "\"}");
        String before = mvc.perform(get("/api/collections/" + id)).andReturn().getResponse().getHeader("ETag");
        lib.upload("Counted too " + u, List.of("Writer " + u), List.of());
        mvc.perform(get("/api/collections/" + id).header("If-None-Match", before)).andExpect(status().isOk());
        assertThat(book).isNotNull();
    }
}
