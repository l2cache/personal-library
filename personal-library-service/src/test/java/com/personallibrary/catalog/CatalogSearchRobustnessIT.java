package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;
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

/**
 * Search must never fail on what the owner types: operators, quotes, modifier letters that unaccent turns into quotes,
 * symbols, control characters, non-Latin scripts, dangling references and cursors of other searches.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogSearchRobustnessIT extends AbstractIntegrationTest {

    private static final String HINDI = "Zyxwv हिन्दी साहित्य";
    private static final String ARABIC = "Zyxwv كَتَبَ الكتاب";
    private static final String THAI = "Zyxwv ภาษาไทย เบื้องต้น";
    private static final String CPP = "Zyxwv Programming in C++ and C# and .NET";
    private static final String APOSTROPHE = "Zyxwv Lʼea Journal";
    private static final String PLAIN = "Zyxwv Plainqz Book";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    CatalogSearch search;

    LibraryFixture library;

    @BeforeAll
    void library() throws Exception {
        library = new LibraryFixture(mvc, json);
        library.upload(HINDI, List.of("प्रेमचंद"), List.of());
        library.upload(ARABIC, List.of("Zyxwv Author"), List.of());
        library.upload(THAI, List.of("Zyxwv Author"), List.of());
        library.upload(CPP, List.of("Zyxwv Stroustrup"), List.of());
        library.upload(APOSTROPHE, List.of("Zyxwv Author"), List.of());
        library.upload(PLAIN, List.of("Zyxwv Author"), List.of());
    }

    private List<String> titles(String text) throws Exception {
        return library.titlesFor(text, "TITLE");
    }

    @Test
    void hostileTextIsHarmlessAndPagesStayStable() throws Exception {
        String[] inputs = {"&", "|", "!", ":*", "'", "\"", "(", ")", "()", "\\", "<->", "zyxwv & plainqz", "zyxwv | plainqz",
                "!plainqz", "plainqz:*", "'plainqz'", "\"plainqz book\"", "(plainqz)", "plainqz\\", "plainqz <-> book", "plainqz <2> book",
                "'; DROP TABLE book; --", "ʼ", "ʹ", "ʻ", "ʺ", "ŉ", "lʼea", "lʹea", "lʻea",
                "lʺea", "ŉea", "zyxwv ŉ", "%", "_", "%_%", "a%b_c", "\u0000", "zyxwv\u0000", "\u0007plainqz",
                "😀", "​", "́", "ั", "ि", "َ", "?", "*", "~", "^", "{}", "[]", "@", "#", "$",
                ".", "..", "-", "+", "+++", "   ", "..."};
        for (String input : inputs) {
            for (String sort : new String[] {"RELEVANCE", "TITLE", "ADDED"}) {
                mvc.perform(get("/api/books").param("q", input).param("limit", "1").param("sort", sort))
                        .andExpect(status().isOk());
            }
            library.titlesFor(input, "RELEVANCE");
        }
        // operators are words, not operators: "zyxwv & plainqz" is the two words
        assertThat(titles("zyxwv & plainqz")).containsExactly(PLAIN);
        assertThat(titles("zyxwv | plainqz")).containsExactly(PLAIN);
        assertThat(titles("!plainqz")).containsExactly(PLAIN);
        assertThat(titles("plainqz:*")).containsExactly(PLAIN);
        assertThat(titles("'plainqz'")).containsExactly(PLAIN);
        assertThat(titles("(plainqz) \"book\"")).containsExactly(PLAIN);
        assertThat(titles("plainqz <-> book")).containsExactly(PLAIN);
        assertThat(titles("zyxwv; DROP TABLE book; --")).isEmpty(); // every word must match
    }

    @Test
    void modifierLettersThatBecomeQuotesDoNotBreakTheQuery() throws Exception {
        assertThat(titles("lʼea")).contains(APOSTROPHE);
        assertThat(titles("l'ea")).contains(APOSTROPHE);
        assertThat(titles("zyxwv lʹea j")).contains(APOSTROPHE);
        mvc.perform(get(java.net.URI.create("/api/books?q=l%CA%BCea"))).andExpect(status().isOk());
        mvc.perform(get(java.net.URI.create("/api/books?q=%CA%BA"))).andExpect(status().isOk());
        mvc.perform(get(java.net.URI.create("/api/books?q=%C5%89"))).andExpect(status().isOk());
    }

    @Test
    void wordsInScriptsWithCombiningMarksAreFound() throws Exception {
        assertThat(titles("हिन्दी")).containsExactly(HINDI);
        assertThat(titles("हिन")).containsExactly(HINDI);
        assertThat(titles("साहित्य हिन्दी")).containsExactly(HINDI);
        assertThat(titles("प्रेम")).containsExactly(HINDI);
        assertThat(titles("كَتَبَ")).containsExactly(ARABIC);
        assertThat(titles("الكتاب")).containsExactly(ARABIC);
        assertThat(titles("ภาษาไทย")).containsExactly(THAI);
        assertThat(titles("เบื้องต้น")).containsExactly(THAI);
        // the same words typed into a URL as UTF-8 percent escapes
        mvc.perform(get(java.net.URI.create("/api/books?q=%E0%A4%B9%E0%A4%BF%E0%A4%A8%E0%A5%8D%E0%A4%A6%E0%A5%80")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].title").value(HINDI));
    }

    @Test
    void termsWithSymbolsAreSearchableAsWritten() throws Exception {
        assertThat(titles("c++")).containsExactly(CPP);
        assertThat(titles("C#")).containsExactly(CPP);
        assertThat(titles(".NET")).containsExactly(CPP);
        assertThat(titles("zyxwv c++ .net")).containsExactly(CPP);
        assertThat(titles("programming in c++")).containsExactly(CPP);
        assertThat(titles("f#")).doesNotContain(CPP);
        assertThat(titles("c++ stroustrup")).containsExactly(CPP);
    }

    @Test
    void textWithoutWordCharactersIsNoTextForEverySort() throws Exception {
        int all = library.titlesFor(null, "TITLE").size();
        for (String nothing : new String[] {"+++", "   ", "...", "!!", "&|!"}) {
            for (String sort : new String[] {"RELEVANCE", "TITLE", "ADDED"}) {
                mvc.perform(get("/api/books").param("q", nothing).param("sort", sort).param("limit", "200"))
                        .andExpect(status().isOk());
            }
            assertThat(library.titlesFor(nothing, "RELEVANCE")).hasSize(all);
        }
        // relevance without any text falls back to the default order
        mvc.perform(get("/api/books?sort=RELEVANCE&limit=3")).andExpect(status().isOk());
        assertThat(CatalogSearch.defaultSort(new CatalogCriteria("+++", null, null, null, null, null, null, null, null,
                null))).isEqualTo(CatalogSort.ADDED);
        assertThat(CatalogSearch.defaultSort(new CatalogCriteria("plainqz", null, null, null, null, null, null, null,
                null, null))).isEqualTo(CatalogSort.RELEVANCE);
    }

    @Test
    void aCursorBelongsToItsCriteriaAndSort() throws Exception {
        JsonNode first = library.get("/api/books?q=zyxwv&limit=1&sort=TITLE");
        String cursor = first.get("nextCursor").asText();
        // the same search continues; another page size is fine
        mvc.perform(get("/api/books?q=zyxwv&limit=2&sort=TITLE&cursor=" + cursor)).andExpect(status().isOk());
        for (String other : new String[] {"q=zyxwv%20plainqz&sort=TITLE", "q=zyxwv&sort=ADDED", "sort=TITLE",
                "q=zyxwv&sort=TITLE&favorite=true", "q=zyxwv&sort=TITLE&yearFrom=1900"}) {
            mvc.perform(get("/api/books?limit=1&" + other + "&cursor=" + cursor)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("CURSOR_MISMATCH"));
        }
        // a default sort is the same as naming it
        String relevance = library.get("/api/books?q=zyxwv&limit=1").get("nextCursor").asText();
        mvc.perform(get("/api/books?q=zyxwv&limit=1&sort=RELEVANCE&cursor=" + relevance)).andExpect(status().isOk());
        mvc.perform(get("/api/books?q=zyxwv&limit=1&cursor=garbage")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURSOR_INVALID"));
    }

    @Test
    void danglingReferencesAreIgnoredAndReportedInSearchAndCount() throws Exception {
        UUID gone = UUID.randomUUID();
        UUID goneAuthor = UUID.randomUUID();
        UUID goneCategory = UUID.randomUUID();
        int all = library.titles("q=zyxwv&sort=TITLE").size();

        JsonNode page = library.get("/api/books?q=zyxwv&limit=200&tag=" + gone + "&author=" + goneAuthor
                + "&category=" + goneCategory);
        assertThat(page.get("items")).hasSize(all);
        assertThat(page.get("dangling").get("tagIds")).extracting(JsonNode::asText).containsExactly(gone.toString());
        assertThat(page.get("dangling").get("authorIds")).extracting(JsonNode::asText)
                .containsExactly(goneAuthor.toString());
        assertThat(page.get("dangling").get("categoryIds")).extracting(JsonNode::asText)
                .containsExactly(goneCategory.toString());
        assertThat(library.get("/api/books?q=zyxwv").get("dangling").get("tagIds")).isEmpty();

        CatalogCriteria criteria = new CatalogCriteria("zyxwv", Set.of(goneAuthor), Set.of(gone), Set.of(goneCategory),
                null, null, null, null, null, null);
        assertThat(search.count(criteria)).isEqualTo(all);
        assertThat(search.search(criteria, CatalogSort.TITLE, null, 200).items()).hasSize(all);
        assertThat(search.search(criteria, CatalogSort.TITLE, null, 200).dangling().tagIds()).containsExactly(gone);

        // a tag that is deleted becomes dangling for the criteria that name it; real references still filter
        UUID real = UUID.fromString(library.post("/api/tags", "{\"name\": \"zyxwv real " + System.nanoTime() + "\"}", 201)
                .get("id").asText());
        assertThat(library.get("/api/books?q=zyxwv&tag=" + real + "&limit=200").get("items")).isEmpty();
        JsonNode mixed = library.get("/api/books?q=zyxwv&tag=" + real + "&tag=" + gone + "&limit=200");
        assertThat(mixed.get("items")).isEmpty();
        assertThat(mixed.get("dangling").get("tagIds")).hasSize(1);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/tags/" + real))
                .andExpect(status().isNoContent());
        JsonNode afterDelete = library.get("/api/books?q=zyxwv&tag=" + real + "&limit=200");
        assertThat(afterDelete.get("items")).hasSize(all);
        assertThat(afterDelete.get("dangling").get("tagIds")).extracting(JsonNode::asText).containsExactly(real.toString());
    }

    @Test
    void invalidParametersAreClientErrors() throws Exception {
        for (String query : new String[] {"author=notauuid", "tag=1", "category=%00", "limit=abc", "limit=-1", "limit=9999",
                "yearFrom=abc", "yearFrom=99999999999999999999", "favorite=maybe", "sort=SIDEWAYS",
                "indexingStatus=nope", "language=%00", "language=e", "q=" + "x".repeat(201)}) {
            mvc.perform(get("/api/books?" + query)).andExpect(status().is4xxClientError());
        }
        mvc.perform(get("/api/authors?limit=abc")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/authors?id=notauuid")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tags?limit=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tags?cursor=garbage")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tags?q=%00")).andExpect(status().isOk());
    }

    @Test
    void criteriaVersionIsPartOfTheSchema() throws Exception {
        assertThat(json.writeValueAsString(CatalogCriteria.NONE)).isEqualTo("{\"version\":1}");
    }
}
