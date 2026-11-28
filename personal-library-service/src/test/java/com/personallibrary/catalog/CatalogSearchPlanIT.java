package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The text condition of the catalog search must be answerable from the GIN indexes. A copy of {@code book_card} (same
 * columns and indexes) is filled with 25,000 cards of varied titles and authors, and the exact condition
 * {@link CatalogCriteriaSql} produces is explained against it. Searches must use bitmap index scans, never a
 * sequential scan of the cards, also for a word that is on a fifth of them. The plans are printed so a review can
 * read them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogSearchPlanIT extends AbstractIntegrationTest {

    private static final String TABLE = "book_card_plan";
    private static final int ROWS = 25_000;

    @Autowired
    JdbcClient jdbc;

    @BeforeAll
    void seed() {
        jdbc.sql("DROP TABLE IF EXISTS " + TABLE).update();
        jdbc.sql("CREATE TABLE " + TABLE + " (LIKE book_card INCLUDING ALL)").update();
        // title words: 80 real words, drawn with a skew so a few are very common, plus 4,000 pseudo words that look
        // like rare terms; authors: 60 given names and 3,000 family names
        jdbc.sql("""
                WITH dict AS (
                    SELECT ARRAY['the','design','patterns','domain','driven','enterprise','architecture','refactoring',
                        'python','java','programming','practical','introduction','complete','guide','handbook',
                        'effective','clean','code','data','systems','distributed','algorithms','structures','history',
                        'philosophy','science','physics','quantum','biology','cell','mind','language','english','world',
                        'war','peace','empire','rome','greece','ancient','modern','art','music','poetry','novel','stories',
                        'letters','essays','theory','practice','cooking','garden','travel','journey','mountain','river',
                        'ocean','night','day','love','death','life','time','space','light','dark','secret','lost','found',
                        'king','queen','book','library','notes','principles','elements','foundations','methods'] AS real_w,
                        (SELECT array_agg(translate(substr(md5('w' || i), 1, 4 + i %% 5), '0123456789', 'ghjklmnprs'))
                         FROM generate_series(1, 4000) i) AS pseudo_w,
                        ARRAY['Eric','Martin','Robert','Kent','Erich','Donald','Barbara','Leslie','Edsger','Grace','Ada',
                        'Alan','John','Jane','Mary','Peter','Paul','Anna','Maria','Ivan','Olga','Hiro','Wei','Li','Omar',
                        'Fatima','Carlos','Lucia','Sven','Ingrid','Pierre','Marie','Hans','Greta','Tomas','Eva','Jorge',
                        'Sofia','Dmitri','Natalia','Ken','Yuki','Raj','Priya','Amir','Layla','Noah','Emma','Liam','Mia',
                        'Oscar','Clara','Felix','Hugo','Ines','Marco','Elena','Luca'] AS given_w),
                words AS (
                    SELECT i, j, CASE WHEN random() < 0.6
                                      THEN d.real_w[1 + floor(power(random(), 2) * array_length(d.real_w, 1))::int]
                                      ELSE d.pseudo_w[1 + floor(random() * array_length(d.pseudo_w, 1))::int] END AS word
                    FROM dict d, generate_series(1, %d) i, generate_series(1, 2 + (i %% 4)) j),
                titles AS (SELECT i, string_agg(word, ' ' ORDER BY j) AS title FROM words GROUP BY i),
                rows AS (
                    SELECT t.i, t.title,
                           d.given_w[1 + floor(random() * array_length(d.given_w, 1))::int] AS first_name,
                           d.pseudo_w[1 + floor(random() * 3000)::int] AS family_name
                    FROM titles t, dict d)
                INSERT INTO %s (book_id, title, authors, author_ids, original_filename, page_count, status,
                                identification_state, has_cover, language, published_year, title_search, authors_search,
                                search_tsv, symbol_terms, catalog_ready_at, created_at)
                SELECT gen_random_uuid(), initcap(title), ARRAY[first_name || ' ' || initcap(family_name)],
                       ARRAY[]::uuid[], 'f.pdf', 100, 'PENDING', 'IDENTIFIED', false,
                       (ARRAY['en','en-GB','de','fr','pt-BR','ru'])[1 + i %% 6], 1950 + i %% 70,
                       lower(unaccent(title)), lower(unaccent(first_name || ' ' || family_name)),
                       setweight(to_tsvector('simple', unaccent(title)), 'A')
                         || setweight(to_tsvector('simple', unaccent(first_name || ' ' || family_name)), 'B'),
                       ARRAY[]::text[], now(), now() - (i || ' seconds')::interval
                FROM rows"""
                .formatted(ROWS, TABLE)).update();
        // a few known books to search for
        jdbc.sql("INSERT INTO " + TABLE + " (book_id, title, authors, author_ids, original_filename, page_count, status,"
                + " identification_state, has_cover, title_search, authors_search, search_tsv, symbol_terms,"
                + " catalog_ready_at, created_at) VALUES"
                + " (gen_random_uuid(), 'Domain-Driven Design Tackling Complexity', ARRAY['Eric Evans'], ARRAY[]::uuid[],"
                + " 'f.pdf', 1, 'PENDING', 'IDENTIFIED', false, 'domain-driven design tackling complexity', 'eric evans',"
                + " setweight(to_tsvector('simple', 'Domain-Driven Design Tackling Complexity'), 'A')"
                + " || setweight(to_tsvector('simple', 'Eric Evans'), 'B'), ARRAY[]::text[], now(), now()),"
                + " (gen_random_uuid(), 'Programming in C++ and C# and .NET', ARRAY['Bjarne Stroustrup'], ARRAY[]::uuid[],"
                + " 'f.pdf', 1, 'PENDING', 'IDENTIFIED', false, 'programming in c++ and c# and .net', 'bjarne stroustrup',"
                + " setweight(to_tsvector('simple', 'Programming in C++ and C# and .NET'), 'A')"
                + " || setweight(to_tsvector('simple', 'Bjarne Stroustrup'), 'B'),"
                + " book_card_symbol_terms('Programming in C++ and C# and .NET Bjarne Stroustrup'), now(), now())").update();
        jdbc.sql("ANALYZE " + TABLE).update();
    }

    @AfterAll
    void drop() {
        jdbc.sql("DROP TABLE IF EXISTS " + TABLE).update();
    }

    private static CatalogCriteria text(String text) {
        return new CatalogCriteria(text, null, null, null, null, null, null, null, null, null);
    }

    /** The plan of the search as {@link CatalogSearch} runs it (relevance order, first page of 48). */
    private String plan(CatalogCriteria criteria) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        String sql = filter.score() == null
                ? "SELECT c.book_id FROM " + TABLE + " c WHERE " + filter.where()
                        + " ORDER BY c.created_at DESC, c.book_id DESC LIMIT 49"
                : "SELECT * FROM (SELECT c.book_id, " + filter.score() + " AS score FROM " + TABLE + " c WHERE "
                        + filter.where() + ") s ORDER BY s.score DESC, s.book_id DESC LIMIT 49";
        List<String> lines = jdbc.sql("EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF) " + sql).params(filter.params())
                .query(String.class).list();
        String plan = String.join("\n", lines);
        System.out.println("PLAN [" + criteria.text() + "]\n" + plan + "\n");
        return plan;
    }

    private long count(CatalogCriteria criteria) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        return jdbc.sql("SELECT count(*) FROM " + TABLE + " c WHERE " + filter.where()).params(filter.params())
                .query(Long.class).single();
    }

    @Test
    void theTableIsRealisticallyVaried() {
        Map<String, Object> stats = jdbc.sql("SELECT count(*) AS rows, count(DISTINCT title_search) AS titles,"
                + " count(DISTINCT authors_search) AS authors FROM " + TABLE).query().singleRow();
        assertThat(((Number) stats.get("rows")).longValue()).isGreaterThanOrEqualTo(25_000);
        assertThat(((Number) stats.get("titles")).longValue()).isGreaterThan(23_000);
        assertThat(((Number) stats.get("authors")).longValue()).isGreaterThan(22_000);
    }

    @Test
    void everySearchUsesTheIndexes() {
        for (String query : new String[] {"domain driven", "eric evans", "tackling complexity", "stroustrup", "c++",
                "c# .net", "programming c++", "domain drivn design", "ericc evans", "the", "the design"}) {
            CatalogCriteria criteria = text(query);
            assertThat(count(criteria)).as(query).isGreaterThanOrEqualTo(1);
            String plan = plan(criteria);
            assertThat(plan).as(query).contains("Bitmap Index Scan").doesNotContain("Seq Scan on " + TABLE);
        }
    }

    @Test
    void filtersCombineWithTheTextIndexes() {
        CatalogCriteria criteria = new CatalogCriteria("domain driven", null, null, null, null, null, Set.of("en"), 1950,
                2030, null);
        String plan = plan(criteria);
        assertThat(plan).contains("Bitmap Index Scan").doesNotContain("Seq Scan on " + TABLE);
    }
}
