package com.personallibrary.organization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
    public record AssignedCategory(UUID id, UUID parentId, String name, TagSource source, Double confidence) {
    }

    private final CategoryRepository categories;
    private final JdbcClient jdbc;
    private final BookService books;
    private final CardFacetProjector facets;

    CategoryService(CategoryRepository categories, JdbcClient jdbc, BookService books, CardFacetProjector facets) {
        this.categories = categories;
        this.jdbc = jdbc;
        this.books = books;
        this.facets = facets;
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
        CategoryTree tree = snapshot();
        tree.checkCreate(parentId, name);
        int ordinal = tree.children(parentId).stream().mapToInt(Category::ordinal).max().orElse(-1) + 1;
        Category saved = saveChecked(() -> categories.save(Category.create(parentId, name, ordinal)));
        return get(saved.id());
    }

    /**
     * Renames and/or reorders among the siblings.
     *
     * @param name    null leaves the name
     * @param ordinal null leaves the position
     */
    @Transactional
    public CategoryNode update(UUID id, String name, Integer ordinal) {
        CategoryTree tree = snapshot();
        Category category = tree.require(id);
        if (name != null) {
            tree.checkRename(id, name);
            category = category.renamed(name);
        }
        if (ordinal != null) {
            category = category.withOrdinal(ordinal);
        }
        Category updated = category;
        saveChecked(() -> categories.save(updated));
        return get(id);
    }

    /**
     * Moves a category to the top level ({@code parentId} null) or under a top-level category (only if it has no
     * subcategories itself). The books of the category follow it.
     */
    @Transactional
    public CategoryNode move(UUID id, UUID parentId) {
        CategoryTree tree = snapshot();
        tree.checkMove(id, parentId);
        Category moved = tree.require(id).movedTo(parentId);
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

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public List<AssignedCategory> categoriesOf(BookId bookId) {
        books.requireExists(bookId);
        return assigned(bookId.value());
    }

    /**
     * Makes {@code categoryIds} the categories of the book. A category already assigned keeps its source; new ones
     * are owner assignments.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND}, {@code CATEGORY_NOT_FOUND} (404)
     */
    @Transactional
    public List<AssignedCategory> replace(BookId bookId, Set<UUID> categoryIds) {
        books.requireExists(bookId);
        CategoryTree tree = snapshot();
        categoryIds.forEach(tree::require);
        Set<UUID> current = new HashSet<>(jdbc.sql("SELECT category_id FROM book_category WHERE book_id = :id")
                .param("id", bookId.value()).query(UUID.class).list());
        for (UUID id : current) {
            if (!categoryIds.contains(id)) {
                jdbc.sql("DELETE FROM book_category WHERE book_id = :book AND category_id = :cat")
                        .param("book", bookId.value()).param("cat", id).update();
            }
        }
        for (UUID id : categoryIds) {
            if (!current.contains(id)) {
                jdbc.sql("INSERT INTO book_category (book_id, category_id, source) VALUES (:book, :cat, 'USER')")
                        .param("book", bookId.value()).param("cat", id).update();
            }
        }
        facets.refresh(bookId.value());
        return assigned(bookId.value());
    }

    private List<AssignedCategory> assigned(UUID bookId) {
        return jdbc.sql("""
                SELECT c.id, c.parent_id, c.name, bc.source, bc.confidence
                FROM book_category bc JOIN category c ON c.id = bc.category_id
                WHERE bc.book_id = :id ORDER BY lower(c.name), c.id""")
                .param("id", bookId)
                .query((rs, row) -> new AssignedCategory(rs.getObject("id", UUID.class),
                        rs.getObject("parent_id", UUID.class), rs.getString("name"),
                        TagSource.valueOf(rs.getString("source")), (Double) rs.getObject("confidence")))
                .list();
    }
}
