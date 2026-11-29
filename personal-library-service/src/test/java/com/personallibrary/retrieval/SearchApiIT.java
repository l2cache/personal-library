package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** The HTTP surface of scope resolution and passage search. */
@AutoConfigureMockMvc
class SearchApiIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;

    @Test
    void resolvingAndSearchingOverHttp() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        String u = String.valueOf(System.nanoTime());
        UUID book = lib.upload("Http Book " + u, List.of("Hanna Http"), List.of());
        RetrievalLibrary.Seeded seeded = new RetrievalLibrary(jdbc, embeddings, spaces, progress).seed(book, 1, true,
                true, List.of(sec("Intro", Kind.CHAPTER, -1, "Qwertyuiop is the sentinel word " + u + "."),
                        sec("Details", Kind.SECTION, 0, "More about the sentinel and its details.")));
        UUID waiting = lib.upload("Http Waiting " + u, List.of("W"), List.of());

        JsonNode resolved = lib.post("/api/scopes/resolve", "{\"kind\":\"SELECTED_BOOKS\",\"bookIds\":[\"" + book + "\",\""
                + waiting + "\"]}", 200);
        assertThat(resolved.get("usable").asBoolean()).isTrue();
        assertThat(resolved.get("books").get(0).get("title").asText()).isEqualTo("Http Book " + u);
        assertThat(resolved.get("excluded").get(0).get("reason").asText()).isEqualTo("INDEXING_IN_PROGRESS");
        assertThat(resolved.get("scope").get("kind").asText()).isEqualTo("SELECTED_BOOKS");

        JsonNode section = lib.post("/api/scopes/resolve", "{\"kind\":\"SECTION\",\"bookId\":\"" + book
                + "\",\"sectionId\":\"" + seeded.sectionIds().get(0) + "\"}", 200);
        assertThat(section.get("section").get("title").asText()).isEqualTo("Intro");
        assertThat(section.get("scope").get("locator").get("path").get(0).asText()).isEqualTo("Intro");

        JsonNode found = lib.post("/api/search/passages", "{\"query\":\"qwertyuiop sentinel " + u + "\",\"scope\":{\"kind\":"
                + "\"BOOK\",\"bookId\":\"" + book + "\"},\"retrieval\":{\"limit\":3}}", 200);
        assertThat(found.get("outcome").asText()).isEqualTo("FOUND");
        JsonNode passage = found.get("passages").get(0);
        assertThat(passage.get("book").get("title").asText()).isEqualTo("Http Book " + u);
        assertThat(passage.get("place").get("headingPath").asText()).isEqualTo("Intro");
        assertThat(passage.get("pdfPageStart").asInt()).isEqualTo(1);
        assertThat(passage.get("printedPageStart").asText()).isEqualTo("11");
        assertThat(passage.get("gaps").toString()).contains("NO_EDITION");
        assertThat(found.get("settings").get("limit").asInt()).isEqualTo(3);
        assertThat(found.get("stats").get("traceId").asText()).isNotBlank();

        JsonNode unusable = lib.post("/api/search/passages", "{\"query\":\"anything\",\"scope\":{\"kind\":\"BOOK\","
                + "\"bookId\":\"" + waiting + "\"}}", 200);
        assertThat(unusable.get("outcome").asText()).isEqualTo("SCOPE_UNUSABLE");
        assertThat(unusable.get("scope").get("problem").get("code").asText()).isEqualTo("NO_READY_BOOKS");

        assertThat(lib.get("/api/search/defaults").get("limit").asInt()).isEqualTo(10);
    }

    @Test
    void badRequestsHaveTheirOwnCodes() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        String scope = "{\"kind\":\"LIBRARY\"}";

        assertThat(lib.post("/api/search/passages", "{\"query\":\"  \",\"scope\":" + scope + "}", 400).get("code").asText())
                .isEqualTo("QUERY_EMPTY");
        assertThat(lib.post("/api/search/passages", "{\"scope\":" + scope + "}", 400).get("code").asText())
                .isEqualTo("QUERY_EMPTY");
        assertThat(lib.post("/api/search/passages", "{\"query\":\"x\",\"scope\":" + scope + ",\"retrieval\":{\"limit\":0}}",
                400).get("code").asText()).isEqualTo("RETRIEVAL_SETTINGS_INVALID");
        assertThat(lib.post("/api/search/passages", "{\"query\":\"x\",\"scope\":{\"kind\":\"BOOK\"}}", 400).get("code")
                .asText()).isEqualTo("SCOPE_INVALID");
        assertThat(lib.post("/api/search/passages", "{\"query\":\"x\",\"scope\":{\"kind\":\"GALAXY\"}}", 400)
                .get("code").asText()).isEqualTo("SCOPE_INVALID");
        assertThat(lib.post("/api/search/passages", "{\"query\":\"x\",\"scope\":" + scope
                + ",\"retrieval\":{\"mode\":\"TELEPATHY\"}}", 400).get("code").asText())
                .isEqualTo("RETRIEVAL_SETTINGS_INVALID");
        assertThat(lib.post("/api/scopes/resolve", "{\"version\":5,\"kind\":\"LIBRARY\"}", 400).get("code").asText())
                .isEqualTo("SCOPE_INVALID");
        assertThat(lib.post("/api/search/passages", "{\"query\":\"" + "a ".repeat(15_000) + "\",\"scope\":" + scope + "}",
                400).get("code").asText()).isEqualTo("QUERY_TOO_LONG");
    }
}
