package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.processing.SectionTree.Kind;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * A search returns {@code limit} rows whenever that many matching rows exist, also with selective filters on a scope
 * large enough for the HNSW path (the exact-scan limit is lowered to 500 chunks here), and it stays inside the scope.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = "personal-library.retrieval.exact-scan-limit=500")
class PassageSearchRecallIT extends AbstractIntegrationTest {

    private static final int BOOKS = 60;
    private static final int CHUNKS = 300;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PassageSearch search;

    String space = "test/recall-" + System.nanoTime();
    int spaceId;
    List<UUID> books = new ArrayList<>();

    @BeforeAll
    void seed() {
        spaceId = SeededPassages.space(jdbc, space, 8);
        for (int b = 0; b < BOOKS; b++) {
            UUID book = SeededPassages.book(jdbc);
            books.add(book);
            jdbc.update("""
                    INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                        char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                    SELECT gen_random_uuid(), ?, n, gen_random_uuid(),
                           CASE WHEN n % 13 = 0 THEN 'BIBLIOGRAPHY' WHEN n % 7 = 0 THEN 'GLOSSARY' ELSE 'CHAPTER' END,
                           'T', 'T', n * 100, n * 100, n * 100 + 100, 1, 1, 50,
                           'passage ' || n || ' of book ' || ?
                               || CASE WHEN n % 50 = 3 THEN ' zanzibar' ELSE '' END,
                           gen_random_uuid()::text
                    FROM generate_series(0, ?) n""", book, b, CHUNKS - 1);
            jdbc.update("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    SELECT c.id, ?, c.book_id,
                           (SELECT array_agg(random()::real) FROM generate_series(1, 8) g WHERE c.id IS NOT NULL)::vector
                    FROM chunk c WHERE c.book_id = ?""", spaceId, book);
            SeededPassages.state(jdbc, book, spaceId, 3, true);
        }
        jdbc.execute("ANALYZE chunk");
        jdbc.execute("ANALYZE chunk_embedding");
    }

    private SearchOptions options(int limit, Set<Kind> kinds) {
        return SearchOptions.of(limit).inSpace(space).withKinds(kinds);
    }

    private static final float[] QUERY = {0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f};

    @Test
    void aRareKindOnALargeScopeStillFillsTheLimit() {
        List<UUID> scope = books.subList(0, 45);
        var found = search.vector(PassageScope.books(scope), QUERY, options(10, EnumSet.of(Kind.BIBLIOGRAPHY)));

        assertThat(found).hasSize(10);
        assertThat(found).allSatisfy(p -> {
            assertThat(p.sectionKind()).isEqualTo(Kind.BIBLIOGRAPHY);
            assertThat(scope).contains(p.bookId());
        });
        assertThat(found).extracting(Passage::score).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void aSelectiveScopeOfThreeBooksStillFillsTheLimit() {
        List<UUID> scope = books.subList(10, 13);
        var found = search.vector(PassageScope.books(scope), QUERY, options(25, EnumSet.of(Kind.GLOSSARY)));
        assertThat(found).hasSize(25).extracting(Passage::bookId).isSubsetOf(scope);
    }

    @Test
    void theApproximateAnswerAgreesWithTheExactOneOnTheTopOfTheList() {
        List<UUID> scope = books.subList(0, 40);
        var found = search.vector(PassageScope.books(scope), QUERY, options(10, EnumSet.of(Kind.CHAPTER)));
        List<UUID> exact = jdbc.queryForList("""
                SELECT c.id FROM chunk c JOIN chunk_embedding ce ON ce.chunk_id = c.id AND ce.space_id = ?
                WHERE c.book_id IN (%s) AND c.section_kind = 'CHAPTER'
                ORDER BY ((ce.embedding::vector(8)) <=> CAST(? AS vector(8))) + 0 LIMIT 10""".formatted(
                scope.stream().map(b -> "'" + b + "'").collect(java.util.stream.Collectors.joining(","))),
                UUID.class, spaceId, "[0.5,0.5,0.5,0.5,0.5,0.5,0.5,0.5]");
        assertThat(exact).hasSize(10);
        assertThat(found).hasSize(10);
        long same = found.stream().map(Passage::chunkId).filter(exact::contains).count();
        assertThat(same).isGreaterThanOrEqualTo(8);
    }

    @Test
    void aSectionSpanFillsTheLimitAndStaysInsideIt() {
        UUID book = books.get(5);
        var found = search.vector(PassageScope.span(book, 3, 3000, 12000), QUERY,
                options(40, EnumSet.of(Kind.CHAPTER, Kind.GLOSSARY, Kind.BIBLIOGRAPHY)));
        assertThat(found).hasSize(40);
        assertThat(found).allSatisfy(p -> {
            assertThat(p.bookId()).isEqualTo(book);
            assertThat(p.coreStart()).isBetween(3000L, 11999L);
        });
    }

    @Test
    void theAnyWordFallbackAppliesTheScopeBeforeItsCandidateCap() {
        UUID book = books.get(59); // the last book: a scan-order cap over the library would never reach it
        var found = search.fullText(PassageScope.books(List.of(book)), "zanzibar nonexistentword", options(5,
                EnumSet.allOf(Kind.class)));
        assertThat(found).hasSize(5).extracting(Passage::bookId).containsOnly(book);
        var span = search.fullText(PassageScope.span(book, 3, 15000, 20000), "zanzibar nonexistentword",
                options(5, EnumSet.allOf(Kind.class)));
        assertThat(span).isNotEmpty().allSatisfy(p -> assertThat(p.coreStart()).isBetween(15000L, 19999L));
    }

    @Test
    void aVeryLongQuestionIsNeverAnSqlError() {
        String question = "word ".repeat(20_000) + "zanzibar";
        var found = search.fullText(PassageScope.library(), question, options(5, EnumSet.allOf(Kind.class)));
        assertThat(found).isNotNull();
        assertThat(search.fullText(PassageScope.library(), "!!! ((( ))) '' \" -- :* & | <->", options(5,
                EnumSet.allOf(Kind.class)))).isEmpty();
        assertThat(search.hybrid(PassageScope.library(), question, QUERY, options(5, EnumSet.allOf(Kind.class))))
                .isNotNull();
    }
}
