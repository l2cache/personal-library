package com.personallibrary.organization;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.organization.CategoryService.CategoryNode;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Categories the model proposes for a book when no existing category fits. A suggestion never becomes a category by
 * itself: the owner accepts it (the category, and the subcategory under it, are created unless they exist, and the book
 * is assigned as the owner's) or dismisses it. Two ways to say no: <em>Dismiss</em> is about this book (the same path
 * is not proposed again for it), <em>Never suggest this category</em> is about the library (the path is not proposed
 * for any book). An accepted path is remembered per book too.
 */
@Service
public class CategorySuggestions {

    public enum Status { OPEN, ACCEPTED, DISMISSED }

    /**
     * @param parentName the proposed top-level category when {@code name} is a subcategory, otherwise null
     * @param llmCallId  the model call that decided that no existing category fits
     * @param categoryId the category the suggestion became (accepted only)
     */
    public record Suggestion(UUID id, UUID bookId, String parentName, String name, Status status, UUID llmCallId,
            UUID categoryId, Instant createdAt, Instant resolvedAt) {
    }

    /**
     * A proposed category path: a top-level category, or a subcategory under a top-level one. {@code existing} marks a
     * path that exists as a category already but that the model may not assign on its own (the owner categorised the
     * book at the top level only): it is a suggestion all the same, accepting it just assigns the book.
     */
    public record Proposal(String parentName, String name, boolean existing) {

        public Proposal(String parentName, String name) {
            this(parentName, name, false);
        }
    }

    /** Books handled by one transaction of a shelf accept. */
    static final int SHELF_CHUNK = 200;
    /** Titles shown with a shelf. */
    static final int SHELF_SAMPLE = 5;

    /**
     * One proposed shelf: the open suggestions that share a folded path. {@code parentName} and {@code name} are the
     * display names of the earliest suggestion; {@code existingCategoryId} is set when the path exists as a category.
     */
    public record Shelf(String path, String parentName, String name, long bookCount, List<String> sampleTitles,
            UUID existingCategoryId) {
    }

    /** A page of shelves, largest first; the totals cover every shelf, not only the page. */
    public record ShelfPage(List<Shelf> items, long totalShelves, long totalBooks) {
    }

    /** A book with an open suggestion on a shelf. */
    public record ShelfBook(UUID bookId, String title) {
    }

    public record ShelfBookPage(List<ShelfBook> items, long total) {
    }

    /**
     * Where an accepted shelf goes. All fields null: the shelf as the model proposed it. {@code name} (and optionally
     * {@code parentName}): the shelf under another name. {@code categoryId}: an existing category or subcategory.
     */
    public record ShelfTarget(String parentName, String name, UUID categoryId) {
        public static final ShelfTarget AS_PROPOSED = new ShelfTarget(null, null, null);
    }

    /**
     * What a shelf action did: {@code books} suggestions closed by this call; {@code categoryId} for an accept;
     * {@code error} the reason the action stopped early (the books counted before it are done), otherwise null.
     */
    public record ShelfResult(String path, UUID categoryId, int books, String error) {
        ShelfResult(String path, UUID categoryId, int books) {
            this(path, categoryId, books, null);
        }
    }

    private final JdbcClient jdbc;
    private final CategoryService categories;
    private final BookService books;
    private final OrganizationLock lock;
    private final TransactionTemplate transaction;

    CategorySuggestions(JdbcClient jdbc, CategoryService categories, BookService books, OrganizationLock lock,
            PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.categories = categories;
        this.books = books;
        this.lock = lock;
        this.transaction = new TransactionTemplate(transactions);
    }

    static String pathKey(String parentName, String name) {
        return (parentName == null ? "" : TextFolding.key(parentName) + "/") + TextFolding.key(name);
    }

    /**
     * The result of a classification run: the open suggestions of this book become exactly these. Accepted and
     * dismissed ones stay and are not proposed again; a path that exists as a category already is not a suggestion.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code CATEGORY_INVALID} (400) for an empty or too long name
     */
    @Transactional
    public void replaceOpen(BookId bookId, List<Proposal> proposals, UUID llmCallId) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        // The ban is read under the bans lock, which "never suggest" holds while it writes the ban and closes rows. It is
        // taken before this transaction touches a suggestion row, so no transaction waits for it while holding the row
        // locks that "never suggest" needs. It is held to the end of this transaction, which only finishes the stage's
        // writes (a few statements; the model calls are long over).
        if (!proposals.isEmpty()) {
            lock.lockBans();
        }
        jdbc.sql("DELETE FROM category_suggestion WHERE book_id = :book AND status = 'OPEN'")
                .param("book", bookId.value()).update();
        if (proposals.isEmpty()) {
            return;
        }
        List<CategoryNode> tree = categories.tree();
        for (Proposal proposal : proposals) {
            String name = checked(proposal.name());
            String parent = proposal.parentName() == null ? null : checked(proposal.parentName());
            if ((!proposal.existing() && exists(tree, parent, name)) || banned(pathKey(parent, name))) {
                continue;
            }
            jdbc.sql("""
                    INSERT INTO category_suggestion (id, book_id, parent_name, name, normalized_path, llm_call_id)
                    VALUES (:id, :book, :parent, :name, :path, :call)
                    ON CONFLICT (book_id, normalized_path) DO NOTHING""")
                    .param("id", UuidV7.generate()).param("book", bookId.value()).param("parent", parent)
                    .param("name", name).param("path", pathKey(parent, name)).param("call", llmCallId).update();
        }
    }

    /** Suggestions, newest first; {@code status} and {@code bookId} narrow the list (null: all). */
    public List<Suggestion> list(Status status, UUID bookId, int limit) {
        return jdbc.sql("""
                SELECT id, book_id, parent_name, name, status, llm_call_id, category_id, created_at, resolved_at
                FROM category_suggestion
                WHERE (CAST(:status AS text) IS NULL OR status = :status) AND (CAST(:book AS uuid) IS NULL OR book_id = :book)
                ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("status", status == null ? null : status.name()).param("book", bookId).param("limit", limit)
                .query((rs, n) -> new Suggestion(rs.getObject("id", UUID.class), rs.getObject("book_id", UUID.class),
                        rs.getString("parent_name"), rs.getString("name"), Status.valueOf(rs.getString("status")),
                        rs.getObject("llm_call_id", UUID.class), rs.getObject("category_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant()))
                .list();
    }

    /**
     * Creates the proposed category (and subcategory) unless they exist, assigns the book as the owner's and closes the
     * suggestion.
     *
     * @throws ApiException {@code CATEGORY_SUGGESTION_NOT_FOUND} (404), {@code CATEGORY_SUGGESTION_RESOLVED} (409)
     */
    @Transactional
    public Suggestion accept(UUID id) {
        lock.lockTaxonomy(); // before the book's lock, the order everywhere
        Suggestion suggestion = open(id);
        UUID target = ensureCategory(suggestion.parentName(), suggestion.name());
        categories.assign(new BookId(suggestion.bookId()), target);
        jdbc.sql("""
                UPDATE category_suggestion SET status = 'ACCEPTED', category_id = :cat, resolved_at = now()
                WHERE id = :id""").param("cat", target).param("id", id).update();
        return one(id);
    }

    /**
     * Closes the suggestion without creating anything; the same path is not proposed again for this book.
     *
     * @throws ApiException {@code CATEGORY_SUGGESTION_NOT_FOUND} (404), {@code CATEGORY_SUGGESTION_RESOLVED} (409)
     */
    @Transactional
    public Suggestion dismiss(UUID id) {
        open(id);
        jdbc.sql("UPDATE category_suggestion SET status = 'DISMISSED', resolved_at = now() WHERE id = :id")
                .param("id", id).update();
        return one(id);
    }

    /**
     * Closes the suggestion for every book: the same path is never proposed again, whatever the book.
     *
     * @throws ApiException {@code CATEGORY_SUGGESTION_NOT_FOUND} (404), {@code CATEGORY_SUGGESTION_RESOLVED} (409)
     */
    @Transactional
    public Suggestion never(UUID id) {
        Suggestion suggestion = open(id);
        String path = pathKey(suggestion.parentName(), suggestion.name());
        lock.lockBans();
        jdbc.sql("INSERT INTO category_suggestion_ban (normalized_path) VALUES (:path) ON CONFLICT DO NOTHING")
                .param("path", path).update();
        jdbc.sql("""
                UPDATE category_suggestion SET status = 'DISMISSED', resolved_at = now()
                WHERE normalized_path = :path AND status = 'OPEN'""").param("path", path).update();
        return require(id);
    }

    /**
     * The category (or subcategory under a top-level one) with these names, created with its parent unless it exists;
     * names are compared folded.
     */
    private UUID ensureCategory(String parentName, String name) {
        lock.lockTaxonomy();
        List<CategoryNode> tree = categories.tree();
        if (parentName == null) {
            CategoryNode found = topLevel(tree, name);
            return found != null ? found.id() : categories.create(name, null).id();
        }
        CategoryNode top = topLevel(tree, parentName);
        UUID parentId = top != null ? top.id() : categories.create(parentName, null).id();
        CategoryNode sub = top == null ? null : top.children().stream()
                .filter(c -> TextFolding.key(c.name()).equals(TextFolding.key(name))).findFirst().orElse(null);
        return sub != null ? sub.id() : categories.create(name, parentId).id();
    }

    // ------------------------------------------------------------------------------------------------------ shelves

    /**
     * The open suggestions grouped by path, the largest shelf first, with a few titles each.
     *
     * @param limit  shelves in the page
     * @param offset shelves skipped
     */
    public ShelfPage shelves(int limit, int offset) {
        long[] totals = jdbc.sql("""
                SELECT count(DISTINCT normalized_path), count(*) FROM category_suggestion WHERE status = 'OPEN'""")
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
        record Row(String path, String parent, String name, long books) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT normalized_path, count(*) AS books,
                       (array_agg(parent_name ORDER BY created_at, id))[1] AS parent_name,
                       (array_agg(name ORDER BY created_at, id))[1] AS name
                FROM category_suggestion WHERE status = 'OPEN'
                GROUP BY normalized_path ORDER BY books DESC, normalized_path
                LIMIT :limit OFFSET :offset""").param("limit", limit).param("offset", offset)
                .query((rs, n) -> new Row(rs.getString("normalized_path"), rs.getString("parent_name"),
                        rs.getString("name"), rs.getLong("books")))
                .list();
        Map<String, List<String>> titles = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            jdbc.sql("""
                    SELECT path, title FROM (
                        SELECT s.normalized_path AS path, COALESCE(c.title, b.original_filename) AS title,
                               row_number() OVER (PARTITION BY s.normalized_path
                                                  ORDER BY COALESCE(c.title, b.original_filename), s.book_id) AS rn
                        FROM category_suggestion s
                        JOIN book b ON b.id = s.book_id
                        LEFT JOIN book_card c ON c.book_id = s.book_id
                        WHERE s.status = 'OPEN' AND s.normalized_path IN (:paths)) t
                    WHERE rn <= :sample ORDER BY path, rn""")
                    .param("paths", rows.stream().map(Row::path).toList()).param("sample", SHELF_SAMPLE)
                    .query((rs, n) -> {
                        titles.computeIfAbsent(rs.getString("path"), k -> new ArrayList<>()).add(rs.getString("title"));
                        return null;
                    }).list();
        }
        List<CategoryNode> tree = categories.tree();
        List<Shelf> items = rows.stream().map(r -> new Shelf(r.path(), r.parent(), r.name(), r.books(),
                titles.getOrDefault(r.path(), List.of()), existing(tree, r.parent(), r.name()))).toList();
        return new ShelfPage(items, totals[0], totals[1]);
    }

    /**
     * The books with an open suggestion on the shelf, by title.
     *
     * @throws ApiException {@code CATEGORY_SHELF_NOT_FOUND} (404) when no suggestion has the path
     */
    public ShelfBookPage shelfBooks(String path, int limit, int offset) {
        requireShelf(path);
        long total = jdbc.sql("""
                SELECT count(*) FROM category_suggestion WHERE normalized_path = :path AND status = 'OPEN'""")
                .param("path", path).query(Long.class).single();
        List<ShelfBook> items = jdbc.sql("""
                SELECT s.book_id, COALESCE(c.title, b.original_filename) AS title
                FROM category_suggestion s
                JOIN book b ON b.id = s.book_id
                LEFT JOIN book_card c ON c.book_id = s.book_id
                WHERE s.normalized_path = :path AND s.status = 'OPEN'
                ORDER BY title, s.book_id LIMIT :limit OFFSET :offset""")
                .param("path", path).param("limit", limit).param("offset", offset)
                .query((rs, n) -> new ShelfBook(rs.getObject("book_id", UUID.class), rs.getString("title"))).list();
        return new ShelfBookPage(items, total);
    }

    /**
     * Accepts a shelf for all its books: the category is created (and its parent) unless a category with the same
     * folded name exists, then every book with an open suggestion on the path is assigned as the owner's and its
     * suggestion closed. Idempotent: a path without open suggestions changes nothing. The books go in transactions of
     * {@value #SHELF_CHUNK}, each taking the books' locks in id order and closing a suggestion only while it is still
     * open, so a suggestion closed or replaced meanwhile (single accept, classification run) is not handled twice.
     *
     * @param target where the books go; {@link ShelfTarget#AS_PROPOSED} for the proposed path
     * @throws ApiException {@code CATEGORY_SHELF_NOT_FOUND} (404), {@code CATEGORY_INVALID} (400) for a bad name or a
     *                      target with both a name and a category, {@code CATEGORY_NOT_FOUND} (404),
     *                      {@code CATEGORY_EXISTS} (409)
     */
    public ShelfResult acceptShelf(String path, ShelfTarget target) {
        requireShelf(path);
        if (target.name() == null && target.parentName() != null
                || target.name() != null && target.categoryId() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_INVALID",
                    "A shelf goes to a new name or to an existing category, not both");
        }
        String parent = target.parentName() == null || target.parentName().isBlank() ? null
                : checked(target.parentName());
        String name = target.name() == null ? null : checked(target.name());
        UUID category = transaction.execute(status -> {
            String[] names = proposedNames(path);
            if (names == null) {
                return null;
            }
            if (target.categoryId() != null) {
                categories.get(target.categoryId());
                return target.categoryId();
            }
            return name != null ? ensureCategory(parent, name) : ensureCategory(names[0], names[1]);
        });
        if (category == null) {
            return new ShelfResult(path, null, 0);
        }
        int accepted = 0;
        while (true) {
            int[] chunk;
            try {
                chunk = transaction.execute(status -> acceptChunk(path, category));
            } catch (ApiException e) {
                if (accepted == 0) {
                    throw e;
                }
                return new ShelfResult(path, category, accepted, e.getMessage());
            }
            if (chunk[0] == 0) {
                break;
            }
            accepted += chunk[1];
        }
        return new ShelfResult(path, category, accepted);
    }

    /** @return {books looked at, suggestions closed by this call} */
    private int[] acceptChunk(String path, UUID category) {
        List<UUID> bookIds = jdbc.sql("""
                SELECT book_id FROM category_suggestion WHERE normalized_path = :path AND status = 'OPEN'
                ORDER BY book_id LIMIT :limit""").param("path", path).param("limit", SHELF_CHUNK)
                .query(UUID.class).list();
        lock.lockAll(bookIds);
        int closed = 0;
        for (UUID bookId : bookIds) {
            int updated = jdbc.sql("""
                    UPDATE category_suggestion SET status = 'ACCEPTED', category_id = :cat, resolved_at = now()
                    WHERE book_id = :book AND normalized_path = :path AND status = 'OPEN'""")
                    .param("cat", category).param("book", bookId).param("path", path).update();
            if (updated > 0) {
                categories.assign(new BookId(bookId), category);
                closed++;
            }
        }
        return new int[] {bookIds.size(), closed};
    }

    /**
     * Dismisses a shelf for all its books: nothing is created, the same path is not proposed again for them.
     *
     * @throws ApiException {@code CATEGORY_SHELF_NOT_FOUND} (404)
     */
    @Transactional
    public ShelfResult dismissShelf(String path) {
        requireShelf(path);
        lockOpenBooks(path);
        return new ShelfResult(path, null, closeOpen(path));
    }

    /**
     * The books' locks, in id order: a classification run of one of them is either done (its row is closed by the
     * caller) or waits and then finds the path closed or banned.
     */
    private void lockOpenBooks(String path) {
        lock.lockAll(jdbc.sql("""
                SELECT book_id FROM category_suggestion WHERE normalized_path = :path AND status = 'OPEN'
                ORDER BY book_id""").param("path", path).query(UUID.class).list());
    }

    /** Dismisses the open suggestions of the path; takes no lock, so it may run while the bans lock is held. */
    private int closeOpen(String path) {
        return jdbc.sql("""
                UPDATE category_suggestion SET status = 'DISMISSED', resolved_at = now()
                WHERE normalized_path = :path AND status = 'OPEN'""").param("path", path).update();
    }

    /**
     * Never suggests the shelf again, for any book; its open suggestions are dismissed.
     *
     * @throws ApiException {@code CATEGORY_SHELF_NOT_FOUND} (404)
     */
    @Transactional
    public ShelfResult neverShelf(String path) {
        requireShelf(path);
        lockOpenBooks(path);
        // after the books' locks, like replaceOpen, which reads the ban under this lock; no lock is taken after it
        lock.lockBans();
        jdbc.sql("INSERT INTO category_suggestion_ban (normalized_path) VALUES (:path) ON CONFLICT DO NOTHING")
                .param("path", path).update();
        return new ShelfResult(path, null, closeOpen(path));
    }

    private void requireShelf(String path) {
        if (path == null || path.isBlank()
                || jdbc.sql("SELECT count(*) FROM category_suggestion WHERE normalized_path = :path")
                        .param("path", path).query(Long.class).single() == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_SHELF_NOT_FOUND",
                    "No category suggestion has the path " + path);
        }
    }

    /** {parentName, name} of the earliest open suggestion on the path; null when none is open. */
    private String[] proposedNames(String path) {
        return jdbc.sql("""
                SELECT parent_name, name FROM category_suggestion WHERE normalized_path = :path AND status = 'OPEN'
                ORDER BY created_at, id LIMIT 1""").param("path", path)
                .query((rs, n) -> new String[] {rs.getString("parent_name"), rs.getString("name")}).optional()
                .orElse(null);
    }

    private static UUID existing(List<CategoryNode> tree, String parent, String name) {
        CategoryNode top = topLevel(tree, parent == null ? name : parent);
        if (top == null || parent == null) {
            return top == null ? null : top.id();
        }
        return top.children().stream().filter(c -> TextFolding.key(c.name()).equals(TextFolding.key(name)))
                .map(CategoryNode::id).findFirst().orElse(null);
    }

    /** Whether the owner asked never to be shown this path. */
    boolean banned(String path) {
        return jdbc.sql("SELECT count(*) FROM category_suggestion_ban WHERE normalized_path = :path")
                .param("path", path).query(Long.class).single() > 0;
    }

    /**
     * The open suggestion, read again under the book's lock: a classification run replaces the open suggestions of a
     * book, so one that was listed a moment ago may be gone or closed by the time the owner acts on it.
     */
    private Suggestion open(UUID id) {
        Suggestion first = find(id);
        if (first == null) {
            throw notFound(id);
        }
        lock.lock(first.bookId());
        Suggestion suggestion = find(id);
        if (suggestion == null) {
            throw notFound(id);
        }
        if (suggestion.status() != Status.OPEN) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_SUGGESTION_RESOLVED",
                    "The suggestion was " + suggestion.status().name().toLowerCase(java.util.Locale.ROOT) + " already");
        }
        return suggestion;
    }

    private static ApiException notFound(UUID id) {
        return new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_SUGGESTION_NOT_FOUND",
                "No category suggestion with id " + id);
    }

    private Suggestion require(UUID id) {
        Suggestion suggestion = find(id);
        if (suggestion == null) {
            throw notFound(id);
        }
        return suggestion;
    }

    private Suggestion find(UUID id) {
        return jdbc.sql("""
                SELECT id, book_id, parent_name, name, status, llm_call_id, category_id, created_at, resolved_at
                FROM category_suggestion WHERE id = :id""").param("id", id)
                .query((rs, n) -> new Suggestion(rs.getObject("id", UUID.class), rs.getObject("book_id", UUID.class),
                        rs.getString("parent_name"), rs.getString("name"), Status.valueOf(rs.getString("status")),
                        rs.getObject("llm_call_id", UUID.class), rs.getObject("category_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant()))
                .optional().orElse(null);
    }

    private Suggestion one(UUID id) {
        return require(id);
    }

    private static CategoryNode topLevel(List<CategoryNode> tree, String name) {
        String key = TextFolding.key(name);
        return tree.stream().filter(c -> TextFolding.key(c.name()).equals(key)).findFirst().orElse(null);
    }

    private static boolean exists(List<CategoryNode> tree, String parent, String name) {
        CategoryNode top = topLevel(tree, parent == null ? name : parent);
        if (top == null) {
            return false;
        }
        return parent == null || top.children().stream()
                .anyMatch(c -> TextFolding.key(c.name()).equals(TextFolding.key(name)));
    }

    private static String checked(String name) {
        String display = name == null ? "" : TextFolding.display(name);
        if (display.isEmpty() || display.length() > CategoryTree.NAME_MAX) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_INVALID",
                    "A category name needs 1 to " + CategoryTree.NAME_MAX + " characters");
        }
        return display;
    }
}
