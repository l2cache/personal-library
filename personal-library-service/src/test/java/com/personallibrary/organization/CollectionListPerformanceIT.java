package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.organization.CollectionService.CollectionView;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The cost of the collection list (what the sidebar loads): 5,000 catalog cards, 25 smart collections (five of them
 * with references that do not exist) and 25 manual ones with 100 books each. The cards and members are inserted
 * directly (the foreign keys to {@code book} are lifted for the duration and restored afterwards, with the rows
 * removed), and the timings are printed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CollectionListPerformanceIT extends AbstractIntegrationTest {

    private static final String MARK = "perf-collections.pdf";

    @Autowired
    JdbcClient jdbc;
    @Autowired
    CollectionService service;

    @BeforeAll
    void seed() {
        jdbc.sql("ALTER TABLE book_card DROP CONSTRAINT book_card_book_id_fkey").update();
        jdbc.sql("ALTER TABLE collection_book DROP CONSTRAINT collection_book_book_id_fkey").update();
        jdbc.sql("""
                INSERT INTO book_card (book_id, title, authors, author_ids, original_filename, page_count, status,
                                       identification_state, has_cover, language, published_year, title_search,
                                       authors_search, search_tsv, symbol_terms, catalog_ready_at, created_at)
                SELECT gen_random_uuid(), 'Title ' || substr(md5(i::text), 1, 6) || ' ' || substr(md5((i + 1)::text), 1, 6), ARRAY['Author ' || substr(md5((i % 300)::text), 1, 6)], ARRAY[]::uuid[], :mark,
                       100, 'READY', 'IDENTIFIED', false, (ARRAY['en','en-GB','de','fr','pt-BR','ru'])[1 + i % 6],
                       1950 + i % 70, 'title ' || substr(md5(i::text), 1, 6) || ' ' || substr(md5((i + 1)::text), 1, 6),
                       'author ' || substr(md5((i % 300)::text), 1, 6),
                       to_tsvector('simple', 'Title ' || substr(md5(i::text), 1, 6) || ' ' || substr(md5((i + 1)::text), 1, 6)), ARRAY[]::text[], now(), now() - (i || ' seconds')::interval
                FROM generate_series(1, 5000) i""").param("mark", MARK).update();
        jdbc.sql("ANALYZE book_card").update();
        for (int i = 0; i < 20; i++) {
            smart("perf smart " + i, switch (i % 4) {
                case 0 -> "{\"version\": 1, \"languages\": [\"en\"], \"yearFrom\": " + (1950 + i) + "}";
                case 1 -> "{\"version\": 1, \"text\": \"" + Integer.toHexString(0x3a0 + i * 7) + "\"}";
                case 2 -> "{\"version\": 1, \"yearFrom\": 1960, \"yearTo\": " + (1990 + i) + ", \"languages\": [\"de\"]}";
                default -> "{\"version\": 1, \"readingStatuses\": [\"UNREAD\"], \"text\": \"" + Integer.toHexString(0x7c0 + i) + "\"}";
            });
        }
        for (int i = 20; i < 25; i++) {
            smart("perf smart " + i, "{\"version\": 1, \"tagIds\": [\"" + java.util.UUID.randomUUID() + "\"]}");
        }
        for (int i = 0; i < 25; i++) {
            java.util.UUID id = java.util.UUID.randomUUID();
            jdbc.sql("INSERT INTO collection (id, kind, name, normalized_name) VALUES (:id, 'MANUAL', :n, :n)")
                    .param("id", id).param("n", "perf manual " + i).update();
            jdbc.sql("""
                    INSERT INTO collection_book (collection_id, book_id, position)
                    SELECT :id, book_id, row_number() OVER () - 1 FROM (
                        SELECT book_id FROM book_card WHERE original_filename = :mark ORDER BY random() LIMIT 100) s"""
                    ).param("id", id).param("mark", MARK).update();
        }
    }

    private void smart(String name, String criteria) {
        jdbc.sql("INSERT INTO collection (id, kind, name, normalized_name, criteria)"
                + " VALUES (:id, 'SMART', :n, :n, CAST(:c AS jsonb))").param("id", java.util.UUID.randomUUID())
                .param("n", name).param("c", criteria).update();
    }

    @AfterAll
    void clean() {
        jdbc.sql("DELETE FROM collection WHERE normalized_name LIKE 'perf %'").update();
        jdbc.sql("DELETE FROM book_card WHERE original_filename = :mark").param("mark", MARK).update();
        jdbc.sql("ALTER TABLE book_card ADD CONSTRAINT book_card_book_id_fkey FOREIGN KEY (book_id)"
                + " REFERENCES book (id) ON DELETE CASCADE").update();
        jdbc.sql("ALTER TABLE collection_book ADD CONSTRAINT collection_book_book_id_fkey FOREIGN KEY (book_id)"
                + " REFERENCES book (id) ON DELETE CASCADE").update();
    }

    @Test
    void theListOfFiftyCollectionsOnFiveThousandBooksIsFast() {
        List<Long> millis = new ArrayList<>();
        List<CollectionView> list = null;
        for (int run = 0; run < 7; run++) {
            long start = System.nanoTime();
            list = service.list(null);
            millis.add((System.nanoTime() - start) / 1_000_000);
        }
        System.out.println("COLLECTION LIST (25 smart + 25 manual, 5000 cards) ms per run: " + millis);
        long perfRows = list.stream().filter(c -> c.name().startsWith("perf ")).count();
        assertThat(perfRows).isEqualTo(50);
        assertThat(list.stream().filter(c -> c.name().startsWith("perf smart")
                && c.state() == CollectionState.NEEDS_ATTENTION)).hasSize(5);
        assertThat(list.stream().filter(c -> c.name().startsWith("perf manual")).allMatch(c -> c.bookCount() == 100))
                .isTrue();
        // generous bound (about 100 ms here) against a regression to per-collection reference checks
        assertThat(millis.stream().sorted().toList().get(3)).isLessThan(600);
    }
}
