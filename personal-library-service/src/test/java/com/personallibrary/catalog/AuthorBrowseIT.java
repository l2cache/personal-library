package com.personallibrary.catalog;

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

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class AuthorBrowseIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    @Test
    void authorsAreListedBySortNameWithCountsAndTheirBooksAreFilterable() throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        String zz = "Zzbrowse" + System.nanoTime();
        UUID one = library.upload("Browse One " + zz, List.of("Anna " + zz + "ova", "Boris " + zz + " Kuznetsov"), List.of());
        library.upload("Browse Two " + zz, List.of("Anna " + zz + "ova"), List.of());
        library.upload("Browse Three " + zz, List.of("Boris " + zz + " Kuznetsov"), List.of());
        library.upload("Browse Four " + zz, List.of("Boris " + zz + " Kuznetsov"), List.of());

        JsonNode page = library.get("/api/authors?q=" + zz.toLowerCase() + "&limit=1");
        assertThat(page.get("items")).hasSize(1);
        assertThat(page.get("nextCursor").isNull()).isFalse();

        List<String> names = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode p = library.get("/api/authors?q=" + zz + "&limit=1" + (cursor == null ? "" : "&cursor=" + cursor));
            p.get("items").forEach(a -> {
                names.add(a.get("displayName").asText());
                counts.add(a.get("bookCount").asInt());
            });
            cursor = p.get("nextCursor").isNull() ? null : p.get("nextCursor").asText();
        } while (cursor != null);
        assertThat(names).containsExactly("Boris " + zz + " Kuznetsov", "Anna " + zz + "ova");
        assertThat(counts).containsExactly(3, 2);

        String boris = library.get("/api/authors?q=" + zz + " kuznetsov").get("items").get(0).get("id").asText();
        JsonNode detail = library.get("/api/authors/" + boris);
        assertThat(detail.get("bookCount").asInt()).isEqualTo(3);
        assertThat(detail.get("sortName").asText()).isEqualTo("Kuznetsov, Boris " + zz);
        assertThat(library.titles("author=" + boris + "&sort=TITLE")).hasSize(3).allMatch(t -> t.contains(zz));
        assertThat(library.get("/api/books/" + one).get("authors")).hasSize(2);
    }

    @Test
    void unknownAuthorsAndBadCursorsAreRejected() throws Exception {
        mvc.perform(get("/api/authors/" + UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AUTHOR_NOT_FOUND"));
        mvc.perform(get("/api/authors?cursor=garbage")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURSOR_INVALID"));
        mvc.perform(get("/api/authors?limit=0")).andExpect(status().isBadRequest());
    }
}
