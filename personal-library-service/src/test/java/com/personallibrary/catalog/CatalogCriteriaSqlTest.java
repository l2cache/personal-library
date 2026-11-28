package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CatalogCriteriaSqlTest {

    private static CatalogCriteria text(String text) {
        return new CatalogCriteria(text, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void emptyCriteriaDoNotFilter() {
        CatalogCriteriaSql.Fragment fragment = CatalogCriteriaSql.of(CatalogCriteria.NONE);
        assertThat(fragment.where()).isEqualTo("TRUE");
        assertThat(fragment.params()).isEmpty();
        assertThat(fragment.score()).isNull();
        assertThat(CatalogCriteria.NONE.isEmpty()).isTrue();
    }

    @Test
    void everyComponentBecomesABoundParameter() {
        UUID tag = UUID.randomUUID();
        UUID author = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        CatalogCriteria c = new CatalogCriteria("Domain Driven", Set.of(author), Set.of(tag), Set.of(category),
                Set.of(ReadingStatus.READING, ReadingStatus.FINISHED), true, Set.of("EN", "pt-BR"), 1990, 2010,
                Set.of(IndexingStatus.PENDING));
        CatalogCriteriaSql.Fragment f = CatalogCriteriaSql.of(c);

        assertThat(f.where()).contains("c.search_tsv @@", "c.author_ids && ", "c.tag_ids @> ", "c.category_ids && ",
                "c.reading_status = ANY", "c.favorite = :favorite", "split_part(c.language",
                "c.published_year >= :yearFrom", "c.published_year <= :yearTo", "c.status = ANY");
        assertThat(f.params()).containsEntry("tsq", "'domain':* & 'driven':*").containsEntry("text", "Domain Driven")
                .containsEntry("authors", "{" + author + "}").containsEntry("tags", "{" + tag + "}")
                .containsEntry("categories", "{" + category + "}")
                .containsEntry("statuses", "{\"READING\",\"FINISHED\"}").containsEntry("favorite", true)
                .containsEntry("languages", "{\"en\",\"pt\"}").containsEntry("yearFrom", 1990)
                .containsEntry("yearTo", 2010).containsEntry("indexing", "{\"PENDING\"}");
        assertThat(f.score()).isNotNull();
    }

    @Test
    void userInputNeverReachesTheSqlText() {
        CatalogCriteriaSql.Fragment f = CatalogCriteriaSql.of(text("x'); DROP TABLE book; --"));
        assertThat(f.where()).doesNotContain("DROP").doesNotContain("x'");
        assertThat(f.params().get("tsq")).isEqualTo("'x':* & 'drop':* & 'table':* & 'book':*");
        assertThatThrownBy(() -> new CatalogCriteria(null, null, null, null, null, null, Set.of("e'n"), null, null,
                null)).isInstanceOf(ApiException.class);
    }

    @Test
    void textWithoutWordsDoesNotFilterAndWordsArePrefixSearched() {
        assertThat(CatalogCriteriaSql.of(text("  ?!  ")).where()).isEqualTo("TRUE");
        assertThat(CatalogCriteriaSql.tsquery("Eric Evans")).isEqualTo("'eric':* & 'evans':*");
        assertThat(CatalogCriteriaSql.tsquery(null)).isNull();
    }

    @Test
    void invalidCriteriaAreRejected() {
        assertThatThrownBy(() -> new CatalogCriteria(null, null, null, null, null, null, null, 2000, 1990, null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> text("x".repeat(201))).isInstanceOf(ApiException.class);
    }

    @Test
    void criteriaSerialiseToStableJsonAndBack() throws Exception {
        ObjectMapper json = new ObjectMapper();
        UUID a = UUID.fromString("00000000-0000-7000-8000-000000000002");
        UUID b = UUID.fromString("00000000-0000-7000-8000-000000000001");
        CatalogCriteria c = new CatalogCriteria(" design  patterns ", null, Set.of(a, b), null,
                Set.of(ReadingStatus.READING), false, Set.of("EN"), null, 2000, null);

        String text = json.writeValueAsString(c);
        assertThat(text).isEqualTo("{\"text\":\"design patterns\",\"tagIds\":[\"" + b + "\",\"" + a
                + "\"],\"readingStatuses\":[\"READING\"],\"favorite\":false,\"languages\":[\"en\"],\"yearTo\":2000}");
        assertThat(json.readValue(text, CatalogCriteria.class)).isEqualTo(c);
        assertThat(json.readValue("{}", CatalogCriteria.class)).isEqualTo(CatalogCriteria.NONE);
    }
}
