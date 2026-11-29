package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.processing.EmbeddingSpaces;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A library of thousands of books: the scope never becomes a bind parameter per book (the driver allows 65,535 binds
 * and a statement with one per book and per term broke at about 2,000 books with HTTP 500). 3,000 books with one
 * passage each are written with set-based statements (about a second), then the library, a collection of 1,500 books and
 * 200 selected books are resolved and searched, over HTTP as well.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LargeScopeIT extends AbstractIntegrationTest {

    static final int BOOKS = 3_000;
    static final int IN_COLLECTION = 1_500;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    ScopeResolver resolver;

    LibraryFixture lib;
    String u = String.valueOf(System.nanoTime());
    String word = "zyxwv" + Long.toString(System.nanoTime(), 36);
    UUID collection;
    List<UUID> selected;

    @BeforeAll
    void seed() throws Exception {
        lib = new LibraryFixture(mvc, json);
        int space = spaces.active().id();
        int dims = spaces.active().dimensions();
        String tagId = lib.post("/api/tags", "{\"name\":\"large" + u + "\"}", 201).get("id").asText();
        jdbc.execute("CREATE TEMP TABLE large_seed AS SELECT n, gen_random_uuid() AS book_id, gen_random_uuid() AS blob_id,"
                + " gen_random_uuid() AS chunk_id FROM generate_series(1, " + BOOKS + ") n");
        jdbc.update("""
                INSERT INTO pdf_blob (id, oid, size_bytes, sha256)
                SELECT blob_id, lo_create(0), 10, replace(blob_id::text, '-', '') || replace(book_id::text, '-', '')
                FROM large_seed""");
        jdbc.update("""
                INSERT INTO book (id, pdf_blob_id, original_filename, page_count, title, title_source,
                                  identification_state, catalog_ready_at, indexing_status)
                SELECT book_id, blob_id, 'large.pdf', 10, 'Large ' || ? || ' ' || n, 'USER', 'SUPPLIED', now(), 'READY'
                FROM large_seed""", u);
        jdbc.update("""
                INSERT INTO book_card (book_id, title, authors, original_filename, page_count, status,
                                       identification_state, has_cover, catalog_ready_at, created_at, title_search, tag_ids)
                SELECT book_id, 'Large ' || ? || ' ' || n, ARRAY['Lara Large'], 'large.pdf', 10, 'READY', 'SUPPLIED',
                       false, now(), now() - make_interval(secs => n), lower('Large ' || ? || ' ' || n),
                       CASE WHEN n <= ? THEN ARRAY[?::uuid] ELSE ARRAY[]::uuid[] END
                FROM large_seed""", u, u, IN_COLLECTION, tagId);
        jdbc.update("""
                INSERT INTO book_tag (book_id, tag_id, source)
                SELECT book_id, ?::uuid, 'USER' FROM large_seed WHERE n <= ?""", tagId, IN_COLLECTION);
        jdbc.update("""
                INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                    char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                SELECT chunk_id, book_id, 0, gen_random_uuid(), 'CHAPTER', 'Title', 'Title', 0, 0, 100, 1, 1, 10,
                       'The passage ' || ? || ' number ' || n, chunk_id::text
                FROM large_seed""", word);
        jdbc.update("""
                INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                SELECT chunk_id, ?, book_id, array_fill((0.01 + (n % 50) / 1000.0)::real, ARRAY[?])::vector
                FROM large_seed""", space, dims);
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                SELECT book_id, 1, now(), 'seed', 1, 0 FROM large_seed""");
        jdbc.update("""
                INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                SELECT book_id, ?, 1, 1, now() FROM large_seed""", space);
        jdbc.execute("ANALYZE");
        collection = UUID.fromString(lib.post("/api/collections", "{\"name\":\"Large " + u
                + "\",\"kind\":\"SMART\",\"criteria\":{\"tagIds\":[\"" + tagId + "\"]}}", 201).get("id").asText());
        selected = jdbc.queryForList("SELECT book_id FROM large_seed WHERE n % 15 = 0 ORDER BY n LIMIT 200", UUID.class);
    }

    private RetrievalResult search(SourceScope scope) {
        return retriever.retrieve(new PassageRetriever.Request(word + " passage number",
                scope, RetrievalSettings.fromJson("{\"limit\":10,\"neighbours\":0}")));
    }

    @Test
    void theWholeLibraryOfThreeThousandBooksIsSearched() {
        ScopeResolution r = resolver.resolve(new SourceScope.Library());
        assertThat(r.usable()).isTrue();
        assertThat(r.bookCount()).isGreaterThanOrEqualTo(BOOKS);
        assertThat(r.books()).hasSize(ScopeResolution.LISTED_BOOKS);

        RetrievalResult found = search(new SourceScope.Library());
        assertThat(found.passages()).hasSize(10);
        // other tests of the run leave books in the library: the word is found among the ten, not exclusively
        assertThat(found.passages()).anySatisfy(p -> assertThat(p.text()).contains(word));
        // a membership test that parsed the id array once per row took 5 to 20 seconds here
        assertThat(found.stats().resolveMs()).isLessThan(1_500);
    }

    @Test
    void aCollectionOfFifteenHundredBooksIsSearchedThroughItsPredicate() {
        ScopeResolution r = resolver.resolve(new SourceScope.OfCollection(collection));
        assertThat(r.usable()).isTrue();
        assertThat(r.bookCount()).isEqualTo(IN_COLLECTION);

        RetrievalResult found = search(new SourceScope.OfCollection(collection));
        assertThat(found.passages()).hasSize(10);
        List<UUID> members = jdbc.queryForList("SELECT book_id FROM book_tag WHERE tag_id = ("
                + "SELECT tag_ids[1] FROM book_card WHERE book_id = ?)", UUID.class, found.passages().get(0).book().id());
        assertThat(found.passages()).allSatisfy(p -> assertThat(members).contains(p.book().id()));
    }

    @Test
    void twoHundredSelectedBooksTravelAsOneArrayNotAsTwoHundredBinds() {
        assertThat(selected).hasSize(200);
        RetrievalResult found = search(new SourceScope.SelectedBooks(selected));

        assertThat(found.scope().bookCount()).isEqualTo(200);
        assertThat(found.passages()).hasSize(10);
        assertThat(found.passages()).allSatisfy(p -> assertThat(selected).contains(p.book().id()));
    }

    @Test
    void overHttpTheLargeScopesAnswerInsteadOfFailing() throws Exception {
        String ids = selected.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        JsonNode viaSelected = lib.post("/api/search/passages", "{\"query\":\"" + word + " passage number\",\"scope\":"
                + "{\"kind\":\"SELECTED_BOOKS\",\"bookIds\":[" + ids + "]}}", 200);
        assertThat(viaSelected.get("passages").size()).isPositive();

        JsonNode viaLibrary = lib.post("/api/search/passages", "{\"query\":\"" + word + " passage number "
                + "and some more terms to count\",\"scope\":{\"kind\":\"LIBRARY\"}}", 200);
        assertThat(viaLibrary.get("passages").size()).isPositive();

        JsonNode viaCollection = lib.post("/api/search/passages", "{\"query\":\"" + word + " passage number\","
                + "\"scope\":{\"kind\":\"COLLECTION\",\"collectionId\":\"" + collection + "\"}}", 200);
        assertThat(viaCollection.get("passages").size()).isPositive();
        JsonNode resolved = lib.post("/api/scopes/resolve", "{\"kind\":\"LIBRARY\"}", 200);
        assertThat(resolved.get("books").size()).isLessThanOrEqualTo(ScopeResolution.LISTED_BOOKS);
        assertThat(resolved.get("bookCount").asInt()).isGreaterThanOrEqualTo(BOOKS);
    }
}
