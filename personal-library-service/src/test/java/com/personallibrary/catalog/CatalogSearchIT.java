package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** Text search, fuzzy title matching, every filter and keyset paging of {@code GET /api/books}. */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogSearchIT extends AbstractIntegrationTest {

    // every book of this class carries the word "quixotic" so that other tests' books never match
    private static final String DDD = "Quixotic Domain Driven Design";
    private static final String REFACTORING = "Quixotic Réfactoring";
    private static final String PATTERNS = "Quixotic Patterns of Enterprise";
    private static final String TOME = "Quixotic Ancient Tome";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    LibraryFixture library;
    UUID ddd;
    UUID refactoring;
    UUID patterns;
    UUID tome;
    UUID tagDdd;
    UUID software;
    UUID design;

    @BeforeAll
    void library() throws Exception {
        library = new LibraryFixture(mvc, json);
        ddd = library.upload(DDD, List.of("Eric Evans"), List.of("Quixotic DDD"));
        refactoring = library.upload(REFACTORING, List.of("Martin Fowler"), List.of("Quixotic Refactoring"));
        patterns = library.upload(PATTERNS, List.of("Martin Fowler"), List.of("Quixotic DDD"));
        tome = library.upload(TOME, List.of("Anon Ymous"), List.of());
        library.patchBook(ddd, "{\"publicationYear\": 2003, \"language\": \"en\"}");
        library.patchBook(refactoring, "{\"publicationYear\": 1999, \"language\": \"en-GB\"}");
        library.patchBook(patterns, "{\"publicationYear\": 2002, \"language\": \"pt-BR\"}");

        tagDdd = UUID.fromString(library.get("/api/books/" + ddd + "/tags").get("tags").get(0).get("id").asText());
        software = UUID.fromString(library.post("/api/categories", "{\"name\": \"Quixotic Software\"}", 201)
                .get("id").asText());
        design = UUID.fromString(library.post("/api/categories",
                "{\"name\": \"Quixotic Design\", \"parentId\": \"" + software + "\"}", 201).get("id").asText());
        library.put("/api/books/" + ddd + "/categories/" + design, "", 200);
        library.put("/api/books/" + refactoring + "/categories/" + software, "", 200);
        library.put("/api/books/" + ddd + "/reading-state", "{\"readingStatus\": \"READING\"}", 200);
        library.put("/api/books/" + refactoring + "/reading-state", "{\"readingStatus\": \"FINISHED\"}", 200);
        library.put("/api/books/" + patterns + "/reading-state", "{\"favorite\": true}", 200);
    }

    private List<String> titles(String query) throws Exception {
        return library.titles("q=quixotic&sort=TITLE&" + query);
    }

    @Test
    void textMatchesWordBeginningsAccentsAndAuthors() throws Exception {
        assertThat(library.titles("q=quixotic domain")).containsExactly(DDD);
        assertThat(library.titles("q=quixotic refact")).containsExactly(REFACTORING);
        assertThat(library.titles("q=QUIXOTIC REFACT")).containsExactly(REFACTORING);
        assertThat(library.titles("q=quixotic fowler")).containsExactlyInAnyOrder(REFACTORING, PATTERNS);
        assertThat(library.titles("q=quixotic anon")).containsExactly(TOME);
        assertThat(library.titles("q=quixotic")).hasSize(4);
        assertThat(library.titles("q=quixotic nosuchword")).isEmpty();
    }

    @Test
    void titleTyposStillFindTheBook() throws Exception {
        assertThat(library.titles("q=quixotic domain drivn desing")).contains(DDD);
        assertThat(library.titles("q=quixotic domian driven design")).contains(DDD);
    }

    @Test
    void relevancePutsTheBestMatchFirstAndPagesAreStable() throws Exception {
        List<String> all = library.titles("q=quixotic domain driven design");
        assertThat(all.get(0)).isEqualTo(DDD);
        assertThat(all).doesNotHaveDuplicates();
        assertThat(library.titles("q=quixotic&sort=RELEVANCE")).hasSize(4).doesNotHaveDuplicates();
    }

    @Test
    void sortsAreStableAcrossKeysetPages() throws Exception {
        assertThat(titles("")).containsExactly(TOME, DDD, PATTERNS, REFACTORING);
        // newest upload first
        assertThat(library.titles("q=quixotic&sort=ADDED")).containsExactly(TOME, PATTERNS, REFACTORING, DDD);
    }

    @Test
    void tagsMustAllBePresent() throws Exception {
        assertThat(titles("tag=" + tagDdd)).containsExactly(DDD, PATTERNS);
        UUID refactoringTag = UUID.fromString(library.get("/api/books/" + refactoring + "/tags").get("tags").get(0)
                .get("id").asText());
        assertThat(titles("tag=" + tagDdd + "&tag=" + refactoringTag)).isEmpty();
    }

    @Test
    void aCategoryAlsoFindsTheBooksOfItsSubcategories() throws Exception {
        assertThat(titles("category=" + software)).containsExactly(DDD, REFACTORING);
        assertThat(titles("category=" + design)).containsExactly(DDD);
    }

    @Test
    void readingStatusFavoriteLanguageAndYearsFilter() throws Exception {
        assertThat(titles("readingStatus=READING")).containsExactly(DDD);
        assertThat(titles("readingStatus=READING&readingStatus=FINISHED")).containsExactly(DDD, REFACTORING);
        assertThat(titles("readingStatus=UNREAD")).containsExactly(TOME, PATTERNS);
        assertThat(titles("favorite=true")).containsExactly(PATTERNS);
        assertThat(titles("favorite=false")).containsExactly(TOME, DDD, REFACTORING);
        assertThat(titles("language=en")).containsExactly(DDD, REFACTORING);
        assertThat(titles("language=pt")).containsExactly(PATTERNS);
        assertThat(titles("yearFrom=2000")).containsExactly(DDD, PATTERNS);
        assertThat(titles("yearTo=2000")).containsExactly(REFACTORING);
        assertThat(titles("yearFrom=2002&yearTo=2002")).containsExactly(PATTERNS);
        assertThat(titles("indexingStatus=PENDING")).hasSize(4);
        assertThat(titles("language=en&yearFrom=2000&readingStatus=READING")).containsExactly(DDD);
    }

    @Test
    void languageTagsAreStoredWithAHyphenAndMatchedByTheirPrimarySubtag() throws Exception {
        UUID book = library.upload("Hyphenated Language " + System.nanoTime(), List.of("Under Score"), List.of());
        library.patchBook(book, "{\"language\": \"pt_BR\"}");
        assertThat(library.get("/api/books/" + book).get("language").asText()).isEqualTo("pt-BR");
        assertThat(jdbc.sql("SELECT language FROM book_card WHERE book_id = :id").param("id", book)
                .query(String.class).single()).isEqualTo("pt-BR");
        assertThat(library.titles("sort=TITLE&language=pt")).contains(PATTERNS)
                .anyMatch(t -> t.startsWith("Hyphenated Language"));
        assertThat(library.titles("sort=TITLE&language=PT_br")).contains(PATTERNS)
                .anyMatch(t -> t.startsWith("Hyphenated Language"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/books/" + book)
                .contentType("application/json").content("{\"language\": \"english\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void byAuthor() throws Exception {
        String fowler = library.get("/api/books/" + refactoring).get("authors").get(0).get("id").asText();
        assertThat(titles("author=" + fowler)).containsExactly(PATTERNS, REFACTORING);
    }

    @Test
    void cardsCarryTheOrganisationState() throws Exception {
        JsonNode items = library.get("/api/books?q=quixotic patterns").get("items");
        assertThat(items.get(0).get("favorite").asBoolean()).isTrue();
        assertThat(items.get(0).get("readingStatus").asText()).isEqualTo("UNREAD");
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        mvc.perform(get("/api/books?yearFrom=2000&yearTo=1990")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CRITERIA_INVALID"));
        mvc.perform(get("/api/books?readingStatus=NOPE")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/books?language=english")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/books?limit=0")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMIT_INVALID"));
        String cursor = library.get("/api/books?limit=1&q=quixotic&sort=TITLE").get("nextCursor").asText();
        mvc.perform(get("/api/books?q=quixotic&sort=ADDED&cursor=" + cursor)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURSOR_MISMATCH"));
        mvc.perform(get("/api/books?q=quixotic&sort=TITLE&cursor=" + cursor + "x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURSOR_INVALID"));
    }

    @Test
    void theCountMatchesTheFilter() {
        CatalogCriteria criteria = new CatalogCriteria("quixotic", null, null, null, null, true, null, null, null, null);
        assertThat(search.count(criteria)).isEqualTo(1);
    }

    @Autowired
    CatalogSearch search;
}
