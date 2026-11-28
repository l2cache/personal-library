package com.personallibrary.organization;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The categories of one book with the rules that keep owner assignments and model assignments apart (immutable; every
 * change returns a new value). A book has at most one row per category.
 *
 * <ul>
 *   <li>The owner assigning a category makes it an owner assignment, also when the model proposed it before.</li>
 *   <li>The owner unassigning a category deletes an owner assignment; a model assignment is kept as rejected, so the
 *       model never assigns it again.</li>
 *   <li>The owner can restore a rejected model assignment; it is shown again with its model provenance.</li>
 *   <li>The model assigns only categories the book has no row for: it neither overrides the owner nor brings back what
 *       the owner rejected.</li>
 * </ul>
 */
public final class BookCategories {

    private final Map<UUID, BookCategory> rows;

    private BookCategories(Map<UUID, BookCategory> rows) {
        this.rows = Map.copyOf(rows);
    }

    public static BookCategories of(Collection<BookCategory> rows) {
        Map<UUID, BookCategory> byId = new HashMap<>();
        rows.forEach(r -> byId.put(r.categoryId(), r));
        return new BookCategories(byId);
    }

    public Collection<BookCategory> rows() {
        return rows.values();
    }

    public BookCategory row(UUID categoryId) {
        return rows.get(categoryId);
    }

    /** The categories the book shows. */
    public Set<UUID> assignedIds() {
        return rows.values().stream().filter(r -> !r.rejectedByUser()).map(BookCategory::categoryId)
                .collect(Collectors.toSet());
    }

    /** The model assignments the owner removed. */
    public Set<UUID> rejectedIds() {
        return rows.values().stream().filter(BookCategory::rejectedByUser).map(BookCategory::categoryId)
                .collect(Collectors.toSet());
    }

    /**
     * The owner assigns a category. The owner's categorisation of a book is authoritative: every model assignment that
     * the owner did not reject is dropped with it (a rejection stays, the model must not bring that category back).
     */
    public BookCategories assigned(UUID categoryId) {
        return with(BookCategory.byUser(categoryId)).withModelCategoriesReplaced(java.util.List.of());
    }

    /** Whether the owner put the book into a category. */
    public boolean hasOwnerCategory() {
        return rows.values().stream().anyMatch(r -> r.source() == TagSource.USER && !r.rejectedByUser());
    }

    public BookCategories unassigned(UUID categoryId) {
        BookCategory row = rows.get(categoryId);
        if (row == null) {
            return this;
        }
        if (row.source() == TagSource.USER) {
            Map<UUID, BookCategory> next = new HashMap<>(rows);
            next.remove(categoryId);
            return new BookCategories(next);
        }
        return with(new BookCategory(categoryId, row.source(), row.confidence(), true, row.llmCallId()));
    }

    public BookCategories restored(UUID categoryId) {
        BookCategory row = rows.get(categoryId);
        if (row == null || !row.rejectedByUser()) {
            return this;
        }
        return with(new BookCategory(categoryId, row.source(), row.confidence(), false, row.llmCallId()));
    }

    /**
     * A new classification run replaces what the previous one assigned: every model row the owner did not reject is
     * dropped, then the given categories are assigned wherever the book has no row yet (the owner's rows and
     * rejections stay as they are).
     */
    public BookCategories withModelCategoriesReplaced(java.util.List<BookCategory> assignments) {
        Map<UUID, BookCategory> kept = new HashMap<>();
        rows.forEach((id, row) -> {
            if (row.source() != TagSource.MODEL || row.rejectedByUser()) {
                kept.put(id, row);
            }
        });
        BookCategories result = new BookCategories(kept);
        for (BookCategory a : assignments) {
            result = result.withModelCategory(a.categoryId(), a.confidence(), a.llmCallId());
        }
        return result;
    }

    /** The model assigns a category; nothing changes when the book has a row for it (assigned or rejected). */
    public BookCategories withModelCategory(UUID categoryId, Double confidence, UUID llmCallId) {
        if (rows.containsKey(categoryId)) {
            return this;
        }
        return with(new BookCategory(categoryId, TagSource.MODEL, confidence, false, llmCallId));
    }

    private BookCategories with(BookCategory row) {
        Map<UUID, BookCategory> next = new HashMap<>(rows);
        next.put(row.categoryId(), row);
        return new BookCategories(next);
    }
}
