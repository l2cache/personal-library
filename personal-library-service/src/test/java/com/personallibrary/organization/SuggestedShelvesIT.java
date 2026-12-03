package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.organization.CategoryService.CategoryNode;
import com.personallibrary.organization.CategoryService.ModelCategory;
import com.personallibrary.organization.CategorySuggestions.Proposal;
import com.personallibrary.organization.CategorySuggestions.Shelf;
import com.personallibrary.organization.CategorySuggestions.ShelfResult;
import com.personallibrary.organization.CategorySuggestions.ShelfTarget;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Suggested shelves: accept, rename, merge, dismiss and never for all the books of a path at once. */
@AutoConfigureMockMvc
class SuggestedShelvesIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    CategorySuggestions suggestions;
    @Autowired
    CategoryService categories;

    private static String unique(String prefix) {
        return prefix + System.nanoTime();
    }

    private List<UUID> books(int n, String prefix) throws Exception {
        LibraryFixture library = new LibraryFixture(mvc, json);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add(library.upload(prefix + " book " + i, "Shelver"));
        }
        return ids;
    }

    private void suggest(List<UUID> books, String parent, String name) {
        for (UUID book : books) {
            suggestions.replaceOpen(new BookId(book), List.of(new Proposal(parent, name)), null);
        }
    }

    private static String path(String parent, String name) {
        return parent.toLowerCase() + "/" + name.toLowerCase();
    }

    private long count(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            spec = spec.param(params[i]);
        }
        return spec.query(Long.class).single();
    }

    private long statusCount(String path, String status) {
        return jdbc.sql("SELECT count(*) FROM category_suggestion WHERE normalized_path = :p AND status = :s")
                .param("p", path).param("s", status).query(Long.class).single();
    }

    private List<UUID> facetCategories(UUID book) {
        return jdbc.sql("SELECT unnest(category_ids) FROM book_card WHERE book_id = :id").param("id", book)
                .query(UUID.class).list();
    }

    private UUID categoryNamed(String name) {
        return categories.tree().stream().flatMap(t -> java.util.stream.Stream.concat(java.util.stream.Stream.of(t),
                t.children().stream())).filter(c -> c.name().equalsIgnoreCase(name)).map(CategoryNode::id)
                .findFirst().orElse(null);
    }

    @Test
    void acceptCreatesTheShelfOnceAssignsAllBooksAndClosesTheSuggestions() throws Exception {
        String parent = unique("Topic");
        String name = unique("Sub");
        List<UUID> books = books(3, "accept");
        suggest(books, parent, name);
        String path = path(parent, name);

        ShelfResult result = suggestions.acceptShelf(path, ShelfTarget.AS_PROPOSED);

        assertThat(result.books()).isEqualTo(3);
        UUID sub = categoryNamed(name);
        assertThat(result.categoryId()).isEqualTo(sub);
        assertThat(categories.tree().stream().filter(t -> t.name().equals(parent))).hasSize(1);
        for (UUID book : books) {
            var state = categories.categoriesOf(new BookId(book));
            assertThat(state.categories()).hasSize(1);
            assertThat(state.categories().get(0).id()).isEqualTo(sub);
            assertThat(state.categories().get(0).source().name()).isEqualTo("USER");
            assertThat(facetCategories(book)).contains(sub);
        }
        assertThat(statusCount(path, "ACCEPTED")).isEqualTo(3);
        assertThat(statusCount(path, "OPEN")).isZero();
        assertThat(count("SELECT count(*) FROM category_suggestion WHERE normalized_path = ? AND category_id = ?",
                path, sub)).isEqualTo(3);

        ShelfResult again = suggestions.acceptShelf(path, ShelfTarget.AS_PROPOSED);
        assertThat(again.books()).isZero();
        assertThat(categories.tree().stream().filter(t -> t.name().equals(parent))).hasSize(1);
        assertThat(categories.categoriesOf(new BookId(books.get(0))).categories()).hasSize(1);
    }

    @Test
    void anExistingParentIsReusedByItsFoldedName() throws Exception {
        String parent = unique("Reuse");
        UUID existing = categories.create(parent.toUpperCase(), null).id();
        String name = unique("Child");
        List<UUID> books = books(1, "reuse");
        suggest(books, parent, name);

        suggestions.acceptShelf(path(parent, name), ShelfTarget.AS_PROPOSED);

        assertThat(categories.tree().stream().filter(t -> t.name().equalsIgnoreCase(parent))).hasSize(1);
        assertThat(categories.get(categoryNamed(name)).parentId()).isEqualTo(existing);
    }

    @Test
    void aShelfCanBeRenamedBeforeItIsAccepted() throws Exception {
        String parent = unique("Old");
        String name = unique("OldName");
        List<UUID> books = books(2, "rename");
        suggest(books, parent, name);
        String newParent = unique("NewTop");
        String newName = unique("NewSub");

        ShelfResult result = suggestions.acceptShelf(path(parent, name), new ShelfTarget(newParent, newName, null));

        assertThat(result.books()).isEqualTo(2);
        assertThat(categoryNamed(parent)).as("the proposed names are not created").isNull();
        assertThat(categoryNamed(name)).isNull();
        UUID sub = categoryNamed(newName);
        assertThat(result.categoryId()).isEqualTo(sub);
        assertThat(categories.get(sub).parentId()).isEqualTo(categoryNamed(newParent));
        for (UUID book : books) {
            assertThat(categories.categoriesOf(new BookId(book)).categories()).extracting(c -> c.id())
                    .containsExactly(sub);
        }
    }

    @Test
    void aShelfCanBeMergedIntoAnExistingCategory() throws Exception {
        String topName = unique("Computing");
        UUID top = categories.create(topName, null).id();
        UUID target = categories.create(unique("Artificial intelligence"), top).id();
        String parent = unique("Short");
        String name = unique("AI");
        List<UUID> books = books(2, "merge");
        suggest(books, parent, name);
        assertThatThrownBy(() -> suggestions.acceptShelf(path(parent, name), new ShelfTarget(null, null,
                UUID.randomUUID()))).isInstanceOf(ApiException.class);
        assertThat(statusCount(path(parent, name), "OPEN")).as("an unknown target changes nothing").isEqualTo(2);
        int before = flat();

        ShelfResult result = suggestions.acceptShelf(path(parent, name), new ShelfTarget(null, null, target));

        assertThat(result.categoryId()).isEqualTo(target);
        assertThat(flat()).as("nothing is created").isEqualTo(before);
        for (UUID book : books) {
            assertThat(categories.categoriesOf(new BookId(book)).categories()).extracting(c -> c.id())
                    .containsExactly(target);
            assertThat(facetCategories(book)).contains(target, top);
        }
    }

    private int flat() {
        return categories.tree().stream().mapToInt(t -> 1 + t.children().size()).sum();
    }

    @Test
    void dismissAndNeverCloseTheShelfForAllItsBooks() throws Exception {
        String parent = unique("Drop");
        String name = unique("Dropped");
        List<UUID> books = books(2, "dismiss");
        suggest(books, parent, name);

        assertThat(suggestions.dismissShelf(path(parent, name)).books()).isEqualTo(2);
        assertThat(statusCount(path(parent, name), "DISMISSED")).isEqualTo(2);
        assertThat(categoryNamed(name)).isNull();
        suggest(books, parent, name);
        assertThat(statusCount(path(parent, name), "OPEN")).as("a dismissed path is not proposed again").isZero();

        String never = unique("Never");
        List<UUID> others = books(2, "never");
        suggest(others, never, "x");
        assertThat(suggestions.neverShelf(path(never, "x")).books()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM category_suggestion_ban WHERE normalized_path = ?",
                path(never, "x"))).isEqualTo(1);
        suggest(books, never, "x");
        assertThat(statusCount(path(never, "x"), "OPEN")).isZero();
        assertThat(suggestions.neverShelf(path(never, "x")).books()).as("repeating is harmless").isZero();
        assertThatThrownBy(() -> suggestions.neverShelf("no/such/shelf")).isInstanceOf(ApiException.class);
    }

    @Test
    void shelvesAreListedLargestFirstWithTitlesAndTheExistingCategory() throws Exception {
        String big = unique("Big");
        String small = unique("Small");
        suggest(books(7, "big"), big, "shelf");
        suggest(books(2, "small"), small, "shelf");
        UUID bigTop = categories.create(big, null).id();

        var page = suggestions.shelves(500, 0);
        List<Shelf> items = page.items();
        int bigAt = indexOf(items, path(big, "shelf"));
        int smallAt = indexOf(items, path(small, "shelf"));
        assertThat(bigAt).isLessThan(smallAt);
        assertThat(items.get(bigAt).bookCount()).isEqualTo(7);
        assertThat(items.get(bigAt).sampleTitles()).hasSize(CategorySuggestions.SHELF_SAMPLE).isSorted();
        assertThat(items.get(bigAt).existingCategoryId()).as("the path is a subcategory that does not exist").isNull();
        assertThat(items.get(smallAt).sampleTitles()).hasSize(2);
        assertThat(page.totalShelves()).isGreaterThanOrEqualTo(2);
        assertThat(suggestions.shelves(1, 0).items()).hasSize(1);

        var rest = suggestions.shelfBooks(path(big, "shelf"), 5, 5);
        assertThat(rest.total()).isEqualTo(7);
        assertThat(rest.items()).hasSize(2);
        assertThat(bigTop).isNotNull();
    }

    private static int indexOf(List<Shelf> items, String path) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).path().equals(path)) {
                return i;
            }
        }
        throw new AssertionError("no shelf " + path);
    }

    @Test
    void theOwnersCategoryStaysAuthoritativeForALaterClassificationRun() throws Exception {
        String parent = unique("Auth");
        String name = unique("Owned");
        UUID other = categories.create(unique("Other"), null).id();
        List<UUID> books = books(1, "authority");
        suggest(books, parent, name);
        suggestions.acceptShelf(path(parent, name), ShelfTarget.AS_PROPOSED);

        boolean applied = categories.replaceModelCategories(new BookId(books.get(0)),
                List.of(new ModelCategory(other, 0.9, null)));

        assertThat(applied).isFalse();
        assertThat(categories.categoriesOf(new BookId(books.get(0))).categories()).extracting(c -> c.id())
                .containsExactly(categoryNamed(name));
    }

    @Test
    void aSingleAcceptRunningAtTheSameTimeLeavesEveryBookAssignedOnce() throws Exception {
        String parent = unique("Race");
        String name = unique("Raced");
        List<UUID> books = books(12, "race");
        suggest(books, parent, name);
        String path = path(parent, name);
        UUID one = jdbc.sql("SELECT id FROM category_suggestion WHERE normalized_path = :p LIMIT 1")
                .param("p", path).query(UUID.class).single();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ShelfResult> bulk = pool.submit(() -> suggestions.acceptShelf(path, ShelfTarget.AS_PROPOSED));
            Future<Object> single = pool.submit(() -> {
                try {
                    return suggestions.accept(one);
                } catch (ApiException e) {
                    assertThat(e.status().value()).isIn(409, 404);
                    return e;
                }
            });
            single.get(60, TimeUnit.SECONDS);
            bulk.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(statusCount(path, "ACCEPTED")).isEqualTo(12);
        assertThat(statusCount(path, "OPEN")).isZero();
        UUID sub = categoryNamed(name);
        assertThat(categories.tree().stream().filter(t -> t.name().equals(parent))).hasSize(1);
        for (UUID book : books) {
            assertThat(categories.categoriesOf(new BookId(book)).categories()).extracting(c -> c.id())
                    .containsExactly(sub);
        }
    }

    @Test
    void aShelfThatFailsAmongSeveralIsReportedAndTheOthersStillRun() throws Exception {
        String parent = unique("Multi");
        String name = unique("Fine");
        suggest(books(1, "multi"), parent, name);

        mvc.perform(post("/api/category-suggestions/shelves/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\": [\"no/such/shelf\", \"" + path(parent, name) + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].error").isNotEmpty())
                .andExpect(jsonPath("$.results[0].books").value(0))
                .andExpect(jsonPath("$.results[1].books").value(1))
                .andExpect(jsonPath("$.results[1].error").isEmpty());
        assertThat(categoryNamed(name)).isNotNull();
    }

    @Test
    void neverSuggestRacingAClassificationRunLeavesNoOpenSuggestionOnTheBannedPath() throws Exception {
        String parent = unique("Banrace");
        String name = unique("Banned");
        List<UUID> books = books(20, "banrace");
        suggest(books.subList(0, 1), parent, name);
        String path = path(parent, name);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> runs = pool.submit(() -> suggest(books, parent, name));
            Future<?> never = pool.submit(() -> suggestions.neverShelf(path));
            runs.get(60, TimeUnit.SECONDS);
            never.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(statusCount(path, "OPEN")).isZero();
        assertThat(count("SELECT count(*) FROM category_suggestion_ban WHERE normalized_path = ?", path)).isEqualTo(1);
    }

    @Test
    void theHttpCallsAcceptRenameAndRefuseBadRequests() throws Exception {
        String parent = unique("Http");
        String name = unique("Shelf");
        suggest(books(2, "http"), parent, name);
        String path = path(parent, name);

        mvc.perform(post("/api/category-suggestions/shelves/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\": [\"" + path + "\", \"" + path + "x\"], \"name\": \"Renamed\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/category-suggestions/shelves/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\": []}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/category-suggestions/shelves/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\": [\"no/such/shelf\"]}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/category-suggestions/shelves").param("limit", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/category-suggestions/shelves/books").param("path", path))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/category-suggestions/shelves/books").param("path", path).param("limit", "1000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/category-suggestions/shelves/books").param("path", path).param("limit", "1001"))
                .andExpect(status().isBadRequest());

        String renamed = unique("HttpRenamed");
        mvc.perform(post("/api/category-suggestions/shelves/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\": [\"" + path + "\"], \"name\": \"" + renamed + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].books").value(2));
        assertThat(categoryNamed(renamed)).isNotNull();
    }
}
