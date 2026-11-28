package com.personallibrary.organization.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategoryService;
import com.personallibrary.organization.CategoryService.CategoryNode;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/categories")
class CategoryController {

    /** A category with its subcategories (none for a subcategory); a parent count includes its subcategories. */
    public record CategoryResponse(UUID id, @Schema(nullable = true) UUID parentId, String name, int ordinal,
            long bookCount, List<CategoryResponse> children) {
        static CategoryResponse of(CategoryNode n) {
            return new CategoryResponse(n.id(), n.parentId(), n.name(), n.ordinal(), n.bookCount(),
                    n.children().stream().map(CategoryResponse::of).toList());
        }
    }

    public record CategoryTreeResponse(List<CategoryResponse> items) {
    }

    public record CategoryCreate(String name, @Schema(nullable = true) UUID parentId) {
    }

    /** A null component leaves the field. */
    public record CategoryPatch(@Schema(nullable = true) String name, @Schema(nullable = true) Integer ordinal) {
    }

    /** {@code parentId} null moves the category to the top level. */
    public record CategoryParent(@Schema(nullable = true) UUID parentId) {
    }

    private final CategoryService categories;

    CategoryController(CategoryService categories) {
        this.categories = categories;
    }

    @Operation(summary = "The two-level taxonomy with book counts")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    CategoryTreeResponse tree() {
        return new CategoryTreeResponse(categories.tree().stream().map(CategoryResponse::of).toList());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CategoryResponse> create(@RequestBody CategoryCreate request) {
        CategoryResponse created = CategoryResponse.of(categories.create(request.name(), request.parentId()));
        return ResponseEntity.created(URI.create("/api/categories/" + created.id())).body(created);
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    CategoryResponse get(@PathVariable UUID id) {
        return CategoryResponse.of(categories.get(id));
    }

    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    CategoryResponse update(@PathVariable UUID id, @RequestBody CategoryPatch patch) {
        return CategoryResponse.of(categories.update(id, patch.name(), patch.ordinal()));
    }

    @Operation(summary = "Moves a category to the top level or under a top-level category without subcategories")
    @PutMapping(path = "/{id}/parent", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    CategoryResponse move(@PathVariable UUID id, @RequestBody CategoryParent parent) {
        return CategoryResponse.of(categories.move(id, parent.parentId()));
    }

    @Operation(summary = "Deletes the category and its subcategories; the books stay in the library")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        categories.delete(id);
    }
}
