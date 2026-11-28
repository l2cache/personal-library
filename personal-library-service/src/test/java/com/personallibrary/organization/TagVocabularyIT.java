package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import db.migration.V100_2__Renormalize_tags_and_rebuild_card_facets;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Paging and label lookup of the tag and author lists behind the searchable filter controls; tag migration. */
@AutoConfigureMockMvc
class TagVocabularyIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    CardFacetProjector projector;
    @Autowired
    BookTagging tagging;

    @Test
    void tagsPageByNameWithoutALimitOfTheVocabulary() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        String unique = "paged" + System.nanoTime();
        for (int i = 0; i < 25; i++) {
            library.post("/api/tags", "{\"name\": \"" + unique + " " + String.format("%02d", i) + "\"}", 201);
        }
        List<String> names = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = library.get("/api/tags?q=" + unique + "&limit=10" + (cursor == null ? "" : "&cursor=" + cursor));
            page.get("items").forEach(t -> names.add(t.get("name").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
            pages++;
        } while (cursor != null);
        assertThat(pages).isEqualTo(3);
        assertThat(names).hasSize(25).doesNotHaveDuplicates().isSorted();

        // more than 500 tags are reachable page by page (no silent cap)
        mvc.perform(get("/api/tags?limit=501")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMIT_INVALID"));
    }

    @Test
    void labelsOfKnownIdsAreResolvedWithoutPaging() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        String unique = "ids" + System.nanoTime();
        UUID a = UUID.fromString(library.post("/api/tags", "{\"name\": \"" + unique + " A\"}", 201).get("id").asText());
        UUID b = UUID.fromString(library.post("/api/tags", "{\"name\": \"" + unique + " B\"}", 201).get("id").asText());
        JsonNode items = library.get("/api/tags?id=" + b + "&id=" + a + "&id=" + UUID.randomUUID()).get("items");
        assertThat(items).extracting(t -> t.get("name").asText()).containsExactly(unique + " A", unique + " B");
        mvc.perform(get("/api/tags?id=" + a)).andExpect(jsonPath("$.nextCursor").isEmpty());

        UUID book = library.upload("Author Lookup " + System.nanoTime(), List.of("Lookup " + unique), List.of());
        String author = library.get("/api/books/" + book).get("authors").get(0).get("id").asText();
        JsonNode authors = library.get("/api/authors?id=" + author + "&id=" + UUID.randomUUID()).get("items");
        assertThat(authors).hasSize(1);
        assertThat(authors.get(0).get("displayName").asText()).isEqualTo("Lookup " + unique);
    }

    @Test
    void migrationGivesLegacyTagsTheNewIdentityAndMergesTheOnesThatNowCoincide() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        String unique = "legacy" + System.nanoTime();
        UUID one = library.upload("Legacy One " + System.nanoTime(), List.of("Tagger"), List.of());
        UUID two = library.upload("Legacy Two " + System.nanoTime(), List.of("Tagger"), List.of());
        UUID three = library.upload("Legacy Three " + System.nanoTime(), List.of("Tagger"), List.of());
        // tags as Step 04 wrote them: identified by the lower-case name only
        UUID plain = legacyTag(unique + " cafe", unique + " cafe", "2020-01-02");
        UUID accented = legacyTag(unique + " Café", unique + " café", "2020-01-01");
        UUID stable = legacyTag(unique + " stable", unique + " stable", "2020-01-03");
        link(one, plain, "USER", false);
        link(two, accented, "USER", false);
        link(three, plain, "MODEL", true);
        link(three, accented, "MODEL", false);
        link(three, stable, "USER", false);
        projector.rebuild(one);
        projector.rebuild(two);
        projector.rebuild(three);

        V100_2__Renormalize_tags_and_rebuild_card_facets.renormalizeTags(jdbc);
        projector.rebuildAll();

        // the oldest of the two coinciding tags survives; its identity is the folded name
        assertThat(jdbc.sql("SELECT count(*) FROM tag WHERE id IN (:a, :b)").param("a", plain).param("b", accented)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT id FROM tag WHERE normalized_name = :n").param("n", unique + " cafe")
                .query(UUID.class).single()).isEqualTo(accented);
        assertThat(jdbc.sql("SELECT name FROM tag WHERE id = :id").param("id", accented).query(String.class).single())
                .isEqualTo(unique + " Café");
        assertThat(jdbc.sql("SELECT normalized_name FROM tag WHERE id = :id").param("id", stable)
                .query(String.class).single()).isEqualTo(unique + " stable");
        // both books show the surviving tag; the rejection on the loser and the visible row on the survivor combine
        assertThat(cardTags(one)).containsExactly(accented);
        assertThat(cardTags(two)).containsExactly(accented);
        assertThat(cardTags(three)).containsExactlyInAnyOrder(accented, stable);
        assertThat(jdbc.sql("SELECT rejected_by_user FROM book_tag WHERE book_id = :b AND tag_id = :t AND source = 'MODEL'")
                .param("b", three).param("t", accented).query(Boolean.class).single()).isFalse();
        // idempotent
        V100_2__Renormalize_tags_and_rebuild_card_facets.renormalizeTags(jdbc);
        assertThat(jdbc.sql("SELECT count(*) FROM tag WHERE normalized_name LIKE :p").param("p", unique + "%")
                .query(Long.class).single()).isEqualTo(2);
    }

    private UUID legacyTag(String name, String normalized, String created) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO tag (id, name, normalized_name, origin, created_at) VALUES (:id, :n, :nn, 'USER',"
                + " CAST(:c AS timestamptz))").param("id", id).param("n", name).param("nn", normalized)
                .param("c", created + " 00:00:00+00").update();
        return id;
    }

    private void link(UUID book, UUID tag, String source, boolean rejected) {
        jdbc.sql("INSERT INTO book_tag (book_id, tag_id, source, rejected_by_user) VALUES (:b, :t, :s, :r)")
                .param("b", book).param("t", tag).param("s", source).param("r", rejected).update();
    }

    private List<UUID> cardTags(UUID book) {
        return jdbc.sql("SELECT unnest(tag_ids) FROM book_card WHERE book_id = :id").param("id", book)
                .query(UUID.class).list();
    }
}
