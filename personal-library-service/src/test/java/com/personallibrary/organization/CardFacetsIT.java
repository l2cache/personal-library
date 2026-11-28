package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.FacetConsistency;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.BookCardRefreshed;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The card facets are derived from their sources by one projector: refreshed with every change, rebuilt on demand,
 * never touched by the catalog's own rewrite of a card, and checked against the sources after every integration test.
 */
@AutoConfigureMockMvc
@RecordApplicationEvents
class CardFacetsIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    CardFacetProjector projector;
    @Autowired
    ApplicationEvents events;

    private Map<String, Object> facets(UUID book) {
        return jdbc.sql("SELECT favorite, reading_status, CAST(tag_ids AS text) AS tag_ids, CAST(category_ids AS text) AS category_ids FROM book_card WHERE book_id = :id")
                .param("id", book).query().singleRow();
    }

    @Test
    void theGuardCatchesAWriteThatSkipsTheRefresh() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        UUID book = library.upload("Guarded " + System.nanoTime(), List.of("Guard"), List.of());
        UUID tag = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        assertThat(FacetConsistency.violations(jdbc)).doesNotContain(book);

        jdbc.sql("INSERT INTO tag (id, name, normalized_name, origin) VALUES (:id, 'guard', :n, 'USER')")
                .param("id", tag).param("n", "guard " + tag).update();
        jdbc.sql("INSERT INTO book_tag (book_id, tag_id, source) VALUES (:b, :t, 'USER')").param("b", book)
                .param("t", tag).update();
        assertThat(FacetConsistency.violations(jdbc)).contains(book);
        projector.rebuild(book);
        assertThat(FacetConsistency.violations(jdbc)).doesNotContain(book);

        jdbc.sql("INSERT INTO reading_state (book_id, favorite) VALUES (:b, true)").param("b", book).update();
        assertThat(FacetConsistency.violations(jdbc)).contains(book);
        projector.rebuild(book);

        jdbc.sql("INSERT INTO category (id, name) VALUES (:id, :n)").param("id", category).param("n", "G " + category)
                .update();
        jdbc.sql("INSERT INTO book_category (book_id, category_id, source) VALUES (:b, :c, 'USER')").param("b", book)
                .param("c", category).update();
        assertThat(FacetConsistency.violations(jdbc)).contains(book);
        // a rejected row is not a facet
        jdbc.sql("UPDATE book_category SET rejected_by_user = true WHERE book_id = :b").param("b", book).update();
        projector.rebuild(book);
        assertThat(facets(book).get("category_ids")).isNotNull();
        assertThat(jdbc.sql("SELECT cardinality(category_ids) FROM book_card WHERE book_id = :b").param("b", book)
                .query(Integer.class).single()).isZero();
        assertThat(FacetConsistency.violations(jdbc)).doesNotContain(book);
    }

    @Test
    void rebuildingIsIdempotentAndRepairsCards() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        UUID book = library.upload("Rebuilt " + System.nanoTime(), List.of("Builder"), List.of("rebuilt tag"));
        library.put("/api/books/" + book + "/reading-state", "{\"favorite\": true, \"readingStatus\": \"READING\"}", 200);
        Map<String, Object> before = facets(book);

        assertThat(projector.rebuild(book)).isTrue();
        assertThat(facets(book)).isEqualTo(before);
        assertThat(projector.rebuildAll()).isGreaterThanOrEqualTo(1);
        assertThat(projector.rebuildAll()).isGreaterThanOrEqualTo(1);
        assertThat(facets(book)).isEqualTo(before);
        assertThat(projector.rebuild(UUID.randomUUID())).isFalse();

        // a damaged card is repaired through the maintenance endpoint
        jdbc.sql("UPDATE book_card SET favorite = false, reading_status = 'UNREAD', tag_ids = ARRAY[]::uuid[]"
                + " WHERE book_id = :id").param("id", book).update();
        assertThat(FacetConsistency.violations(jdbc)).contains(book);
        mvc.perform(post("/api/maintenance/card-facets").param("bookId", book.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rebuilt").value(1));
        assertThat(facets(book)).isEqualTo(before);
        mvc.perform(post("/api/maintenance/card-facets")).andExpect(status().isOk())
                .andExpect(jsonPath("$.rebuilt").isNumber());
    }

    @Test
    void theCatalogRewritesACardWithoutTouchingOrRefreshingItsFacets() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        UUID book = library.upload("Facets Stay " + System.nanoTime(), List.of("Keeper"), List.of("stays"));
        library.put("/api/books/" + book + "/reading-state", "{\"favorite\": true}", 200);
        // the creation of the card published exactly one refresh
        assertThat(refreshesOf(book)).isEqualTo(1);

        // a facet value that does not follow from the sources survives the rewrite: the projector never writes it
        jdbc.sql("UPDATE book_card SET reading_status = 'FINISHED' WHERE book_id = :id").param("id", book).update();
        library.patchBook(book, "{\"title\": \"Facets Stay Renamed " + System.nanoTime() + "\"}");

        assertThat(facets(book).get("reading_status")).isEqualTo("FINISHED");
        assertThat(facets(book).get("favorite")).isEqualTo(true);
        assertThat(refreshesOf(book)).as("a rewrite of an existing card refreshes no facets").isEqualTo(1);
        projector.rebuild(book);
        assertThat(facets(book).get("reading_status")).isEqualTo("UNREAD");
    }

    private long refreshesOf(UUID book) {
        return events.stream(BookCardRefreshed.class).filter(e -> e.bookId().value().equals(book)).count();
    }
}
