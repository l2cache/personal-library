package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** The scope and the retrieval settings as values: validation, JSON round trip, tolerant reading. */
class ScopeAndSettingsValueTest {

    private static final UUID ID = UUID.fromString("0196a000-0000-7000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("0196a000-0000-7000-8000-000000000002");

    @Test
    void everyKindSurvivesAJsonRoundTrip() {
        SectionLocator locator = new SectionLocator(Kind.CHAPTER, List.of("Part I", "Chapter 2"), 1, 3);
        List<SourceScope> scopes = List.of(new SourceScope.Library(), new SourceScope.OfCollection(ID),
                new SourceScope.SelectedBooks(List.of(ID, OTHER)), new SourceScope.OneBook(ID),
                new SourceScope.OfSection(ID, OTHER, locator), new SourceScope.OfSection(ID, null, locator));
        for (SourceScope scope : scopes) {
            assertThat(SourceScope.fromJson(scope.toJson())).isEqualTo(scope);
            assertThat(StoredScope.read(scope.toJson()).scope()).isEqualTo(scope);
        }
        assertThat(new SourceScope.Library().toJson()).isEqualTo("{\"version\":1,\"kind\":\"LIBRARY\"}");
    }

    @Test
    void theReaderIsTolerant() {
        assertThat(SourceScope.fromJson("{\"kind\":\"BOOK\",\"bookId\":\"" + ID + "\",\"future\":[1,2],\"bookIds\":[]}"))
                .isEqualTo(new SourceScope.OneBook(ID));
        assertThat(SourceScope.fromJson("{\"kind\":\"LIBRARY\",\"collectionId\":\"" + ID + "\"}"))
                .isEqualTo(new SourceScope.Library());
    }

    @Test
    void scopesThatCannotBeEvaluatedFaithfullyAreRefused() {
        for (String json : List.of("{\"version\":2,\"kind\":\"LIBRARY\"}", "{\"kind\":\"GALAXY\"}", "{\"version\":1}",
                "{\"kind\":\"BOOK\"}", "{\"kind\":\"SELECTED_BOOKS\",\"bookIds\":[]}", "{\"kind\":\"SECTION\",\"bookId\":\""
                        + ID + "\"}", "not json", "[]")) {
            assertThatThrownBy(() -> SourceScope.fromJson(json)).as(json).isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).code()).isEqualTo("SCOPE_INVALID");
            assertThat(StoredScope.read(json).readable()).as(json).isFalse();
            assertThat(StoredScope.read(json).problem()).as(json).isNotBlank();
        }
    }

    @Test
    void selectedBooksAreDistinctInTheOwnersOrderAndBounded() {
        assertThat(new SourceScope.SelectedBooks(List.of(OTHER, ID, OTHER)).bookIds()).containsExactly(OTHER, ID);
        List<UUID> many = java.util.stream.IntStream.range(0, SourceScope.MAX_BOOKS + 1)
                .mapToObj(i -> UUID.randomUUID()).toList();
        assertThatThrownBy(() -> new SourceScope.SelectedBooks(many)).isInstanceOf(ApiException.class);
    }

    @Test
    void emptyJsonIsTheDefaultSettings() {
        RetrievalSettings defaults = RetrievalSettings.fromJson("{}");
        assertThat(defaults).isEqualTo(RetrievalSettings.defaults());
        assertThat(defaults.version()).isEqualTo(1);
        assertThat(defaults.mode()).isEqualTo(RetrievalSettings.SearchMode.HYBRID);
        assertThat(defaults.limit()).isEqualTo(10);
        assertThat(defaults.candidates()).isEqualTo(60);
        assertThat(defaults.rrfK()).isEqualTo(60);
        assertThat(defaults.diversify()).isTrue();
        assertThat(defaults.perBookMin()).isEqualTo(2);
        assertThat(defaults.effectivePerBookMax()).isEqualTo(5);
        assertThat(defaults.neighbours()).isEqualTo(1);
        assertThat(defaults.includeBibliography()).isFalse();
        assertThat(defaults.relevance().enabled()).isFalse();
        assertThat(defaults.kinds()).doesNotContain(Kind.CONTENTS, Kind.INDEX, Kind.BIBLIOGRAPHY);
        assertThat(defaults.kinds()).contains(Kind.CHAPTER, Kind.GLOSSARY, Kind.FRONT_MATTER);
    }

    @Test
    void settingsRoundTripAndBibliographyIsOnlyOnRequest() {
        RetrievalSettings custom = RetrievalSettings.fromJson("{\"limit\":20,\"candidates\":100,\"includeBibliography\":true,"
                + "\"relevance\":{\"enabled\":true,\"threshold\":0.8,\"vendor\":\"OpenAI\",\"minKept\":3},\"unknown\":1}");
        assertThat(RetrievalSettings.fromJson(custom.toJson())).isEqualTo(custom);
        assertThat(custom.kinds()).contains(Kind.BIBLIOGRAPHY).doesNotContain(Kind.CONTENTS, Kind.INDEX);
        assertThat(custom.relevance().vendor()).isEqualTo("openai");
        assertThat(custom.relevance().maxCandidates()).isNull();
        assertThat(custom.relevance().candidates(custom.limit())).isEqualTo(20);
        assertThat(RetrievalSettings.fromJson("{\"limit\":30,\"relevance\":{\"enabled\":true}}").relevance()
                .candidates(30)).isEqualTo(30);
    }

    @Test
    void invalidSettingsAreRefusedWithTheirOwnCode() {
        for (String json : List.of("{\"limit\":0}", "{\"limit\":51}", "{\"candidates\":5,\"limit\":10}",
                "{\"version\":2}", "{\"vectorWeight\":0,\"textWeight\":0}", "{\"vectorWeight\":-1}", "{\"neighbours\":4}",
                "{\"relevance\":{\"threshold\":1.5}}", "{\"relevance\":{\"vendor\":\"acme\"}}",
                "{\"perBookFloor\":1.5}", "{\"perBookMin\":11}")) {
            assertThatThrownBy(() -> RetrievalSettings.fromJson(json)).as(json).isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).code()).isEqualTo("RETRIEVAL_SETTINGS_INVALID");
        }
    }
}
