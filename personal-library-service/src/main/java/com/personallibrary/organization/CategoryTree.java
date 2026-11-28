package com.personallibrary.organization;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;

/**
 * All categories as a tree, and the rules of the taxonomy: two levels (a category with optional subcategories),
 * sibling names unique ignoring case. Pure logic over a snapshot; {@link CategoryService} loads the snapshot and
 * saves what the checks allow.
 */
public final class CategoryTree {

    public static final int NAME_MAX = 100;

    private final Map<UUID, Category> byId = new HashMap<>();

    public CategoryTree(Collection<Category> categories) {
        categories.forEach(c -> byId.put(c.id(), c));
    }

    /** @throws ApiException {@code CATEGORY_NOT_FOUND} (404) */
    public Category require(UUID id) {
        Category category = byId.get(id);
        if (category == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "No category with id " + id);
        }
        return category;
    }

    public boolean contains(UUID id) {
        return byId.containsKey(id);
    }

    /** Children of {@code parentId} (null: the top level) in display order. */
    public List<Category> children(UUID parentId) {
        List<Category> result = new ArrayList<>();
        for (Category c : byId.values()) {
            if (java.util.Objects.equals(c.parentId(), parentId)) {
                result.add(c);
            }
        }
        result.sort(Comparator.comparingInt(Category::ordinal)
                .thenComparing(c -> c.name().toLowerCase(Locale.ROOT)).thenComparing(Category::id));
        return result;
    }

    /** The ids of the categories themselves and of all their ancestors. */
    public Set<UUID> withAncestors(Collection<UUID> ids) {
        Set<UUID> result = new HashSet<>();
        for (UUID id : ids) {
            Category c = byId.get(id);
            while (c != null && result.add(c.id())) {
                c = c.parentId() == null ? null : byId.get(c.parentId());
            }
        }
        return result;
    }

    /** The category and its subcategories. */
    public Set<UUID> subtree(UUID id) {
        Set<UUID> result = new HashSet<>();
        result.add(id);
        children(id).forEach(c -> result.add(c.id()));
        return result;
    }

    /** @throws ApiException {@code CATEGORY_NOT_FOUND}, {@code CATEGORY_TOO_DEEP}, {@code CATEGORY_EXISTS}, {@code CATEGORY_INVALID} */
    public void checkCreate(UUID parentId, String name) {
        checkName(name);
        if (parentId != null && require(parentId).parentId() != null) {
            throw tooDeep();
        }
        checkNameFree(parentId, name, null);
    }

    /**
     * A category can move to the top level, or under a top-level category if it has no subcategories itself.
     *
     * @throws ApiException {@code CATEGORY_NOT_FOUND}, {@code CATEGORY_TOO_DEEP}, {@code CATEGORY_EXISTS}
     */
    public void checkMove(UUID id, UUID newParentId) {
        Category category = require(id);
        if (newParentId != null) {
            Category parent = require(newParentId);
            if (parent.id().equals(id)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_INVALID",
                        "A category cannot be its own parent");
            }
            if (parent.parentId() != null || !children(id).isEmpty()) {
                throw tooDeep();
            }
        }
        checkNameFree(newParentId, category.name(), id);
    }

    /** @throws ApiException {@code CATEGORY_EXISTS} (409), {@code CATEGORY_INVALID} (400) */
    public void checkRename(UUID id, String name) {
        checkName(name);
        checkNameFree(require(id).parentId(), name, id);
    }

    public static void checkName(String name) {
        if (name == null || name.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_INVALID", "A category needs a name");
        }
        if (Category.displayName(name).length() > NAME_MAX) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_INVALID",
                    "A category name has at most " + NAME_MAX + " characters");
        }
    }

    private void checkNameFree(UUID parentId, String name, UUID exceptId) {
        String key = Category.displayName(name).toLowerCase(Locale.ROOT);
        for (Category sibling : children(parentId)) {
            if (!sibling.id().equals(exceptId) && sibling.name().toLowerCase(Locale.ROOT).equals(key)) {
                throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_EXISTS",
                        "'" + Category.displayName(name) + "' exists already at this level");
            }
        }
    }

    private static ApiException tooDeep() {
        return new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_TOO_DEEP",
                "Categories have two levels: a subcategory cannot have subcategories");
    }
}
