package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.conversation.internal.CompareService;
import com.personallibrary.conversation.internal.IntentRouter;
import com.personallibrary.model.CallContext;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A scope of more books than the resolution lists ({@value ScopeResolution#LISTED_BOOKS}), whose listed books all have one
 * author: the other author is among the books that are not listed, and the comparison still sees them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CompareLargeScopeIT extends AbstractIntegrationTest {

    static final int BOOKS = 260;
    static final int BY_FIRST = 240;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    ScopeResolver resolver;
    @Autowired
    IntentRouter router;
    @Autowired
    CompareService compare;

    String u = Long.toString(System.nanoTime(), 36);
    String word = "qwertz" + u;

    @BeforeAll
    void seed() {
        int space = spaces.active().id();
        int dims = spaces.active().dimensions();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        for (UUID[] author : new UUID[][] {{first}, {second}}) {
            String name = author[0].equals(first) ? "Lara Large " + u : "Max Large " + u;
            jdbc.update("INSERT INTO author (id, display_name, sort_name, normalized_name) VALUES (?, ?, ?, ?)", author[0],
                    name, name, name.toLowerCase());
        }
        jdbc.execute("CREATE TEMP TABLE cmp_seed AS SELECT n, gen_random_uuid() AS book_id, gen_random_uuid() AS blob_id,"
                + " gen_random_uuid() AS chunk_id FROM generate_series(1, " + BOOKS + ") n");
        jdbc.update("""
                INSERT INTO pdf_blob (id, oid, size_bytes, sha256)
                SELECT blob_id, lo_create(0), 10, replace(blob_id::text, '-', '') || replace(book_id::text, '-', '')
                FROM cmp_seed""");
        jdbc.update("""
                INSERT INTO book (id, pdf_blob_id, original_filename, page_count, title, title_source,
                                  identification_state, catalog_ready_at, indexing_status)
                SELECT book_id, blob_id, 'large.pdf', 10, 'Cmp ' || ? || ' ' || n, 'USER', 'SUPPLIED', now(), 'READY'
                FROM cmp_seed""", u);
        jdbc.update("""
                INSERT INTO book_author (book_id, ordinal, author_id)
                SELECT book_id, 0, CASE WHEN n <= ? THEN ?::uuid ELSE ?::uuid END FROM cmp_seed""", BY_FIRST, first, second);
        jdbc.update("""
                INSERT INTO book_card (book_id, title, authors, original_filename, page_count, status,
                                       identification_state, has_cover, catalog_ready_at, created_at, title_search,
                                       author_ids)
                SELECT book_id, 'Cmp ' || ? || ' ' || n,
                       ARRAY[CASE WHEN n <= ? THEN 'Lara Large ' || ? ELSE 'Max Large ' || ? END], 'large.pdf', 10, 'READY',
                       'SUPPLIED', false, now(), now() - make_interval(secs => n), lower('Cmp ' || ? || ' ' || n),
                       ARRAY[CASE WHEN n <= ? THEN ?::uuid ELSE ?::uuid END]
                FROM cmp_seed""", u, BY_FIRST, u, u, u, BY_FIRST, first, second);
        jdbc.update("""
                INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                    char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                SELECT chunk_id, book_id, 0, gen_random_uuid(), 'CHAPTER', 'Title', 'Title', 0, 0, 100, 1, 1, 10,
                       'The passage ' || ? || ' number ' || n, chunk_id::text
                FROM cmp_seed""", word);
        jdbc.update("""
                INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                SELECT chunk_id, ?, book_id, array_fill((0.01 + (n % 50) / 1000.0)::real, ARRAY[?])::vector
                FROM cmp_seed""", space, dims);
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                SELECT book_id, 1, now(), 'seed', 1, 0 FROM cmp_seed""");
        jdbc.update("""
                INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                SELECT book_id, ?, 1, 1, now() FROM cmp_seed""", space);
        jdbc.execute("ANALYZE");
    }

    @Test
    void theAuthorBeyondTheListedBooksIsCountedAndTheComparisonIsOffered() {
        ScopeResolution resolution = resolver.resolve(new SourceScope.Library());

        assertThat(resolution.bookCount()).isEqualTo(BOOKS);
        assertThat(resolution.books()).hasSize(ScopeResolution.LISTED_BOOKS);
        List<String> listedAuthors = new ArrayList<>();
        resolution.books().forEach(b -> listedAuthors.addAll(b.authors()));
        assertThat(listedAuthors).as("every listed book is by the first author").allMatch(a -> a.startsWith("Lara"));

        assertThat(router.hasSeveralAuthors(resolution)).isTrue();
        assertThat(router.options(resolution)).contains(Intent.COMPARE);
    }

    @Test
    void theCoverageCountsTheAuthorsOfAllTheBooksOfTheScope() {
        ScopeResolution resolution = resolver.resolve(new SourceScope.Library());

        CompareService.Gathered gathered = compare.gather(word + " passage number", resolution,
                RetrievalSettings.fromJson("{}"), new CallContext(null, "test", null, null, null, null));

        Comparison.ComparisonCoverage coverage = gathered.coverage();
        assertThat(coverage.booksInScope()).isEqualTo(BOOKS);
        assertThat(coverage.authorsInScope()).isEqualTo(2);
        List<String> named = new ArrayList<>(coverage.withoutEvidence());
        named.addAll(coverage.omitted());
        gathered.voices().forEach(v -> named.add(v.name()));
        assertThat(named).anyMatch(n -> n.startsWith("Max Large")).anyMatch(n -> n.startsWith("Lara Large"));
    }
}
