package com.personallibrary.organization;

import java.time.Instant;
import java.util.List;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * Categories the model proposes for a book when no existing category fits. A suggestion never becomes a category by
 * itself: the owner accepts it (the category, and the subcategory under it, are created unless they exist, and the book
 * is assigned as the owner's) or dismisses it. A dismissed or accepted path is remembered per book, so a later
 * classification run does not propose it again.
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

    /** A proposed category path: a top-level category, or a subcategory under a top-level one. */
    public record Proposal(String parentName, String name) {
    }

    private final JdbcClient jdbc;
    private final CategoryService categories;
    private final BookService books;
    private final OrganizationLock lock;

    CategorySuggestions(JdbcClient jdbc, CategoryService categories, BookService books, OrganizationLock lock) {
        this.jdbc = jdbc;
        this.categories = categories;
        this.books = books;
        this.lock = lock;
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
        jdbc.sql("DELETE FROM category_suggestion WHERE book_id = :book AND status = 'OPEN'")
                .param("book", bookId.value()).update();
        List<CategoryNode> tree = categories.tree();
        for (Proposal proposal : proposals) {
            String name = checked(proposal.name());
            String parent = proposal.parentName() == null ? null : checked(proposal.parentName());
            if (exists(tree, parent, name)) {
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
        Suggestion suggestion = open(id);
        List<CategoryNode> tree = categories.tree();
        CategoryNode top = suggestion.parentName() == null ? null : topLevel(tree, suggestion.parentName());
        UUID target;
        if (suggestion.parentName() == null) {
            CategoryNode found = topLevel(tree, suggestion.name());
            target = found != null ? found.id() : categories.create(suggestion.name(), null).id();
        } else {
            UUID parentId = top != null ? top.id() : categories.create(suggestion.parentName(), null).id();
            CategoryNode sub = top == null ? null : top.children().stream()
                    .filter(c -> TextFolding.key(c.name()).equals(TextFolding.key(suggestion.name()))).findFirst()
                    .orElse(null);
            target = sub != null ? sub.id() : categories.create(suggestion.name(), parentId).id();
        }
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

    private Suggestion open(UUID id) {
        Suggestion suggestion = find(id);
        if (suggestion == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_SUGGESTION_NOT_FOUND",
                    "No category suggestion with id " + id);
        }
        if (suggestion.status() != Status.OPEN) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_SUGGESTION_RESOLVED",
                    "The suggestion was " + suggestion.status().name().toLowerCase(java.util.Locale.ROOT) + " already");
        }
        lock.lock(suggestion.bookId());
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
        return find(id);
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
