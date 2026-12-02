package com.personallibrary.organization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.personallibrary.catalog.BookService;
import com.personallibrary.organization.internal.CategoryRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The owner's subject taxonomy (two levels) and the categories of books. The rules are in {@link CategoryTree}.
 * Removing or moving a category changes the card facets of the books below it, which are refreshed in the same
 * transaction.
 */
@Service
public class CategoryService {

    /** A category with its subcategories; a parent's {@code bookCount} includes the books of its subcategories. */
    public record CategoryNode(UUID id, UUID parentId, String name, int ordinal, long bookCount,
            List<CategoryNode> children) {
    }

    /** A category of a book; {@code source} says who assigned it, {@code confidence} is the model's. */
    public record AssignedCategory(UUID id, UUID parentId, String name, TagSource source, Double confidence,
            UUID llmCallId) {
    }

    /** A model assignment the owner removed; it can be restored. */
    public record RejectedCategory(UUID id, UUID parentId, String name) {
    }

    /** The categories of a book: those it shows and the model assignments the owner removed. */
    public record BookCategoryState(List<AssignedCategory> categories, List<RejectedCategory> rejected) {
    }

    /** A category the model proposes for a book. */
    public record ModelCategory(UUID categoryId, double confidence, UUID llmCallId) {
    }

    private final CategoryRepository categories;
    private final JdbcClient jdbc;
    private final BookService books;
    private final CardFacetProjector facets;
    private final OrganizationLock lock;

    CategoryService(CategoryRepository categories, JdbcClient jdbc, BookService books, CardFacetProjector facets,
            OrganizationLock lock) {
        this.categories = categories;
        this.jdbc = jdbc;
        this.books = books;
        this.facets = facets;
        this.lock = lock;
    }

    private CategoryTree snapshot() {
        return new CategoryTree(categories.findAll());
    }

    /** The whole taxonomy: top-level categories in display order, each with its subcategories. */
    public List<CategoryNode> tree() {
        CategoryTree tree = snapshot();
        Map<UUID, Long> counts = new HashMap<>();
        jdbc.sql("SELECT cat.id, (SELECT count(*) FROM book_card c WHERE c.category_ids @> ARRAY[cat.id]) AS books"
                + " FROM category cat").query((rs, row) -> {
                    counts.put(rs.getObject(1, UUID.class), rs.getLong(2));
                    return null;
                }).list();
        List<CategoryNode> roots = new ArrayList<>();
        for (Category top : tree.children(null)) {
            List<CategoryNode> subs = tree.children(top.id()).stream().map(c -> node(c, counts, List.of())).toList();
            roots.add(node(top, counts, subs));
        }
        return roots;
    }

    private static CategoryNode node(Category c, Map<UUID, Long> counts, List<CategoryNode> children) {
        return new CategoryNode(c.id(), c.parentId(), c.name(), c.ordinal(), counts.getOrDefault(c.id(), 0L),
                children);
    }

    /** @throws ApiException {@code CATEGORY_NOT_FOUND} (404) */
    public CategoryNode get(UUID id) {
        snapshot().require(id);
        return flatten(tree()).stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    private static List<CategoryNode> flatten(List<CategoryNode> nodes) {
        List<CategoryNode> all = new ArrayList<>();
        for (CategoryNode n : nodes) {
            all.add(n);
            all.addAll(flatten(n.children()));
        }
        return all;
    }

    /**
     * @throws ApiException {@code CATEGORY_TOO_DEEP}, {@code CATEGORY_EXISTS}, {@code CATEGORY_INVALID},
     *                      {@code CATEGORY_NOT_FOUND}
     */
    @Transactional
    public CategoryNode create(String name, UUID parentId) {
        lock.lockTaxonomy();
        CategoryTree tree = snapshot();
        tree.checkCreate(parentId, name);
        int ordinal = tree.nextOrdinal(parentId);
        Category saved = saveChecked(() -> categories.save(Category.create(parentId, name, ordinal)));
        return get(saved.id());
    }

    /**
     * Renames and/or repositions among the siblings.
     *
     * @param name    null leaves the name
     * @param ordinal null leaves the position; must not be negative
     */
    @Transactional
    public CategoryNode update(UUID id, String name, Integer ordinal) {
        lock.lockTaxonomy();
        CategoryTree tree = snapshot();
        Category category = tree.require(id);
        if (name != null) {
            tree.checkRename(id, name);
            category = category.renamed(name);
        }
        if (ordinal != null) {
            CategoryTree.checkOrdinal(ordinal);
            category = category.withOrdinal(ordinal);
        }
        Category updated = category;
        saveChecked(() -> categories.save(updated));
        return get(id);
    }

    /**
     * Moves a category one place up or down among its siblings; at the first or last place nothing changes. The
     * siblings are renumbered in their display order, so equal or gapped positions are repaired on the way.
     */
    @Transactional
    public CategoryNode shift(UUID id, CategoryTree.Direction direction) {
        CategoryTree tree = snapshot();
        Map<UUID, Integer> changed = tree.shifted(id, direction);
        for (Map.Entry<UUID, Integer> entry : changed.entrySet()) {
            Category category = tree.require(entry.getKey()).withOrdinal(entry.getValue());
            saveChecked(() -> categories.save(category));
        }
        return get(id);
    }

    /**
     * Moves a category to the top level ({@code parentId} null) or under a top-level category (only if it has no
     * subcategories itself). It becomes the last of its new siblings; the books of the category follow it.
     */
    @Transactional
    public CategoryNode move(UUID id, UUID parentId) {
        lock.lockTaxonomy();
        CategoryTree tree = snapshot();
        tree.checkMove(id, parentId);
        Category moved = tree.require(id).movedTo(parentId).withOrdinal(tree.nextOrdinal(parentId));
        saveChecked(() -> categories.save(moved));
        facets.refresh(booksIn(Set.of(id)));
        return get(id);
    }

    /** Deletes the category with its subcategories; books are only unassigned, never deleted. */
    @Transactional
    public void delete(UUID id) {
        CategoryTree tree = snapshot();
        tree.require(id);
        Set<UUID> affected = new HashSet<>(booksIn(tree.subtree(id)));
        categories.deleteById(id);
        facets.refresh(affected);
    }

    private List<UUID> booksIn(Set<UUID> categoryIds) {
        return jdbc.sql("SELECT DISTINCT book_id FROM book_category WHERE category_id = ANY (CAST(:ids AS uuid[]))")
                .param("ids", categoryIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")))
                .query(UUID.class).list();
    }

    private static Category saveChecked(Supplier<Category> save) {
        try {
            return save.get();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_EXISTS", "A category with this name exists already");
        } catch (OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_CONFLICT",
                    "The category was changed meanwhile; try again");
        }
    }

    /** @throws ApiException {@code CATEGORY_NOT_FOUND} (404) */
    public void requireExists(UUID id) {
        snapshot().require(id);
    }

    /** A category of a book as the book shows it, without its ancestors. */
    public record CategoryRef(UUID id, String name) {
    }

    /** The categories each of the books shows (not the rejected ones), by name, in one statement. */
    public java.util.Map<UUID, List<CategoryRef>> shownCategoriesOf(java.util.Collection<UUID> bookIds) {
        java.util.Map<UUID, List<CategoryRef>> result = new java.util.HashMap<>();
        if (bookIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                SELECT bc.book_id, c.id, c.name FROM book_category bc JOIN category c ON c.id = bc.category_id
                WHERE bc.book_id = ANY (:books) AND NOT bc.rejected_by_user ORDER BY c.name""")
                .param("books", bookIds.toArray(UUID[]::new)).query((rs, row) -> {
                    result.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                            .add(new CategoryRef(rs.getObject(2, UUID.class), rs.getString(3)));
                    return null;
                }).list();
        return result;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookCategoryState categoriesOf(BookId bookId) {
        books.requireExists(bookId);
        return state(load(bookId.value()));
    }

    /**
     * The owner assigns a category to the book (a subcategory or a top-level one). An assignment the model made
     * becomes the owner's. Nothing else on the book changes.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND}, {@code CATEGORY_NOT_FOUND} (404)
     */
    @Transactional
    public BookCategoryState assign(BookId bookId, UUID categoryId) {
        books.requireExists(bookId);
        snapshot().require(categoryId);
        lock.lock(bookId.value());
        BookCategories before = load(bookId.value());
        BookCategories after = before.assigned(categoryId);
        save(bookId.value(), before, after);
        return state(after);
    }

    /**
     * The owner removes a category from the book: an owner assignment is deleted, a model assignment is kept as
     * rejected so the model does not assign it again. A category the book does not show is left as it is.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public BookCategoryState unassign(BookId bookId, UUID categoryId) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        BookCategories before = load(bookId.value());
        BookCategories after = before.unassigned(categoryId);
        save(bookId.value(), before, after);
        return state(after);
    }

    /**
     * The owner takes back a model assignment they removed.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public BookCategoryState restore(BookId bookId, UUID categoryId) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        BookCategories before = load(bookId.value());
        BookCategories after = before.restored(categoryId);
        save(bookId.value(), before, after);
        return state(after);
    }

    /**
     * Assigns categories the model identified. A category the book has a row for (assigned by the owner, assigned
     * before or rejected by the owner) is skipped; categories that no longer exist are skipped too.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public void assignModelCategories(BookId bookId, List<ModelCategory> proposals) {
        books.requireExists(bookId);
        CategoryTree tree = snapshot();
        lock.lock(bookId.value());
        BookCategories before = load(bookId.value());
        BookCategories after = before;
        for (ModelCategory proposal : proposals) {
            if (tree.contains(proposal.categoryId())) {
                after = after.withModelCategory(proposal.categoryId(), proposal.confidence(), proposal.llmCallId());
            }
        }
        save(bookId.value(), before, after);
    }

    /**
     * The result of a classification run: the model's categories of this book become exactly these (see
     * {@link BookCategories#withModelCategoriesReplaced}). The owner's categorisation is authoritative: when the book
     * has a category of the owner, <em>read under the book's lock now</em> (a model call takes minutes), nothing is
     * assigned and the model's earlier assignments are removed. Model assignments the owner removed are never touched;
     * categories that no longer exist are skipped.
     *
     * @return whether the assignments were applied; false when the owner has categorised the book
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public boolean replaceModelCategories(BookId bookId, List<ModelCategory> assignments) {
        books.requireExists(bookId);
        CategoryTree tree = snapshot();
        lock.lock(bookId.value());
        BookCategories before = load(bookId.value());
        if (before.hasOwnerCategory()) {
            save(bookId.value(), before, before.withModelCategoriesReplaced(List.of()));
            return false;
        }
        List<BookCategory> rows = assignments.stream().filter(a -> tree.contains(a.categoryId()))
                .map(a -> new BookCategory(a.categoryId(), TagSource.MODEL, a.confidence(), false, a.llmCallId()))
                .toList();
        save(bookId.value(), before, before.withModelCategoriesReplaced(rows));
        return true;
    }

    /** Whether the owner put the book into a category (and is therefore the only one who categorises it). */
    public boolean hasOwnerCategory(BookId bookId) {
        books.requireExists(bookId);
        return load(bookId.value()).hasOwnerCategory();
    }

    private BookCategories load(UUID bookId) {
        return BookCategories.of(jdbc.sql("""
                SELECT category_id, source, confidence, rejected_by_user, llm_call_id
                FROM book_category WHERE book_id = :id""")
                .param("id", bookId)
                .query((rs, row) -> new BookCategory(rs.getObject("category_id", UUID.class),
                        TagSource.valueOf(rs.getString("source")), (Double) rs.getObject("confidence"),
                        rs.getBoolean("rejected_by_user"), rs.getObject("llm_call_id", UUID.class)))
                .list());
    }

    /** Writes the difference between two states, row by row, then refreshes the card. */
    private void save(UUID bookId, BookCategories before, BookCategories after) {
        boolean changed = false;
        for (BookCategory row : before.rows()) {
            if (after.row(row.categoryId()) == null) {
                changed = true;
                jdbc.sql("DELETE FROM book_category WHERE book_id = :book AND category_id = :cat")
                        .param("book", bookId).param("cat", row.categoryId()).update();
            }
        }
        for (BookCategory row : after.rows()) {
            if (!row.equals(before.row(row.categoryId()))) {
                changed = true;
                jdbc.sql("""
                        INSERT INTO book_category (book_id, category_id, source, confidence, rejected_by_user,
                                                   llm_call_id)
                        VALUES (:book, :cat, :source, :confidence, :rejected, :call)
                        ON CONFLICT (book_id, category_id) DO UPDATE SET source = EXCLUDED.source,
                            confidence = EXCLUDED.confidence, rejected_by_user = EXCLUDED.rejected_by_user,
                            llm_call_id = EXCLUDED.llm_call_id""")
                        .param("book", bookId).param("cat", row.categoryId()).param("source", row.source().name())
                        .param("confidence", row.confidence()).param("rejected", row.rejectedByUser())
                        .param("call", row.llmCallId()).update();
            }
        }
        if (changed) {
            facets.refresh(bookId);
        }
    }

    private BookCategoryState state(BookCategories current) {
        Map<UUID, Category> byId = new HashMap<>();
        categories.findAllById(current.rows().stream().map(BookCategory::categoryId).toList())
                .forEach(c -> byId.put(c.id(), c));
        List<AssignedCategory> shown = new ArrayList<>();
        List<RejectedCategory> rejected = new ArrayList<>();
        for (BookCategory row : current.rows()) {
            Category category = byId.get(row.categoryId());
            if (row.rejectedByUser()) {
                rejected.add(new RejectedCategory(category.id(), category.parentId(), category.name()));
            } else {
                shown.add(new AssignedCategory(category.id(), category.parentId(), category.name(), row.source(),
                        row.confidence(), row.llmCallId()));
            }
        }
        shown.sort(Comparator.comparing((AssignedCategory c) -> c.name().toLowerCase(Locale.ROOT))
                .thenComparing(AssignedCategory::id));
        rejected.sort(Comparator.comparing((RejectedCategory c) -> c.name().toLowerCase(Locale.ROOT))
                .thenComparing(RejectedCategory::id));
        return new BookCategoryState(shown, rejected);
    }
}
