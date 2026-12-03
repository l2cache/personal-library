package com.personallibrary.organization.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategorySuggestions;
import com.personallibrary.organization.CategorySuggestions.Shelf;
import com.personallibrary.organization.CategorySuggestions.ShelfBook;
import com.personallibrary.organization.CategorySuggestions.ShelfResult;
import com.personallibrary.organization.CategorySuggestions.ShelfTarget;
import com.personallibrary.organization.CategorySuggestions.Status;
import com.personallibrary.organization.CategorySuggestions.Suggestion;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Categories the model proposed for books; the owner accepts or dismisses them. */
@RestController
@RequestMapping("/api/category-suggestions")
class CategorySuggestionController {

    /**
     * {@code parentName} is the proposed top-level category when {@code name} is a subcategory. {@code llmCallId} is the
     * model call that decided that no existing category fits; {@code categoryId} the category an accepted suggestion
     * became.
     */
    public record CategorySuggestionResponse(UUID id, UUID bookId, @Schema(nullable = true) String parentName,
            String name, Status status, @Schema(nullable = true) UUID llmCallId,
            @Schema(nullable = true) UUID categoryId, Instant createdAt, @Schema(nullable = true) Instant resolvedAt) {
        static CategorySuggestionResponse of(Suggestion s) {
            return new CategorySuggestionResponse(s.id(), s.bookId(), s.parentName(), s.name(), s.status(),
                    s.llmCallId(), s.categoryId(), s.createdAt(), s.resolvedAt());
        }
    }

    public record CategorySuggestionsResponse(List<CategorySuggestionResponse> items) {
    }

    /**
     * Shelves to act on, by folded path. {@code parentName}/{@code name} accept the shelf under another name,
     * {@code categoryId} into an existing category; both need exactly one path and apply to accept only.
     */
    public record ShelfActionRequest(List<String> paths, @Schema(nullable = true) String parentName,
            @Schema(nullable = true) String name, @Schema(nullable = true) UUID categoryId) {
    }

    public record ShelfActionResponse(List<ShelfResultResponse> results) {
        static ShelfActionResponse of(List<ShelfResult> results) {
            return new ShelfActionResponse(results.stream()
                    .map(r -> new ShelfResultResponse(r.path(), r.categoryId(), r.books(), r.error())).toList());
        }
    }

    /**
     * {@code books}: suggestions this call closed; {@code categoryId}: the category an accept used; {@code error}: why
     * the shelf stopped early (the books counted are done), null when it finished.
     */
    public record ShelfResultResponse(String path, @Schema(nullable = true) UUID categoryId, int books,
            @Schema(nullable = true) String error) {
    }

    /**
     * {@code path} is the folded path to send back; {@code parentName} and {@code name} are the display names;
     * {@code existingCategoryId} is the category the path already is.
     */
    public record ShelfResponse(String path, @Schema(nullable = true) String parentName, String name, long bookCount,
            List<String> sampleTitles, @Schema(nullable = true) UUID existingCategoryId) {
        static ShelfResponse of(Shelf s) {
            return new ShelfResponse(s.path(), s.parentName(), s.name(), s.bookCount(), s.sampleTitles(),
                    s.existingCategoryId());
        }
    }

    public record ShelvesResponse(List<ShelfResponse> items, long totalShelves, long totalBooks) {
    }

    public record ShelfBookResponse(UUID bookId, String title) {
        static ShelfBookResponse of(ShelfBook b) {
            return new ShelfBookResponse(b.bookId(), b.title());
        }
    }

    public record ShelfBooksResponse(List<ShelfBookResponse> items, long total) {
    }

    private static final int PATHS_MAX = 50;

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CategorySuggestionController.class);

    private final CategorySuggestions suggestions;

    CategorySuggestionController(CategorySuggestions suggestions) {
        this.suggestions = suggestions;
    }

    @Operation(summary = "Lists the categories the model proposed",
            description = "Newest first. status narrows to OPEN, ACCEPTED or DISMISSED; bookId to one book.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    CategorySuggestionsResponse list(@RequestParam(required = false) Status status,
            @RequestParam(required = false) UUID bookId, @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID", "The limit must be between 1 and 500");
        }
        return new CategorySuggestionsResponse(suggestions.list(status, bookId, limit).stream()
                .map(CategorySuggestionResponse::of).toList());
    }

    @Operation(summary = "Accepts a suggestion",
            description = "Creates the proposed category (and subcategory) unless they exist, assigns the book as the"
                    + " owner's and closes the suggestion.")
    @PostMapping(path = "/{id}/accept", produces = MediaType.APPLICATION_JSON_VALUE)
    CategorySuggestionResponse accept(@PathVariable UUID id) {
        return CategorySuggestionResponse.of(suggestions.accept(id));
    }

    @Operation(summary = "Dismisses a suggestion",
            description = "Nothing is created; the same path is not proposed again for this book.")
    @PostMapping(path = "/{id}/dismiss", produces = MediaType.APPLICATION_JSON_VALUE)
    CategorySuggestionResponse dismiss(@PathVariable UUID id) {
        return CategorySuggestionResponse.of(suggestions.dismiss(id));
    }

    @Operation(summary = "Never suggest this category",
            description = "Closes the suggestion and remembers its path for the whole library: no book is offered it"
                    + " again. Creating the category by hand makes the suggestion moot.")
    @PostMapping(path = "/{id}/never", produces = MediaType.APPLICATION_JSON_VALUE)
    CategorySuggestionResponse never(@PathVariable UUID id) {
        return CategorySuggestionResponse.of(suggestions.never(id));
    }

    @Operation(summary = "Lists the proposed shelves",
            description = "Open suggestions grouped by folded path, the largest first, with the count, a few titles and"
                    + " the existing category when the path exists. limit 1-500 (default 200), offset 0-based shelves.")
    @GetMapping(path = "/shelves", produces = MediaType.APPLICATION_JSON_VALUE)
    ShelvesResponse shelves(@RequestParam(defaultValue = "200") int limit, @RequestParam(defaultValue = "0") int offset) {
        page(limit, 500, offset);
        var page = suggestions.shelves(limit, offset);
        return new ShelvesResponse(page.items().stream().map(ShelfResponse::of).toList(), page.totalShelves(),
                page.totalBooks());
    }

    @Operation(summary = "Lists the books of a shelf",
            description = "Books with an open suggestion on the path, by title. limit 1-1000 (default 50), offset"
                    + " 0-based. 404 CATEGORY_SHELF_NOT_FOUND for an unknown path.")
    @GetMapping(path = "/shelves/books", produces = MediaType.APPLICATION_JSON_VALUE)
    ShelfBooksResponse shelfBooks(@RequestParam String path, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        page(limit, 1000, offset);
        var page = suggestions.shelfBooks(path, limit, offset);
        return new ShelfBooksResponse(page.items().stream().map(ShelfBookResponse::of).toList(), page.total());
    }

    @Operation(summary = "Accepts shelves for all their books",
            description = "Per path: creates the category (and parent) unless one with the same folded name exists,"
                    + " assigns every book with an open suggestion as the owner's and closes the suggestions."
                    + " With parentName/name the shelf is renamed, with categoryId it goes into an existing category"
                    + " (one path only). Repeating it changes nothing.")
    @PostMapping(path = "/shelves/accept", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ShelfActionResponse acceptShelves(@RequestBody ShelfActionRequest request) {
        List<String> paths = paths(request);
        boolean targeted = request.name() != null || request.parentName() != null || request.categoryId() != null;
        if (targeted && paths.size() != 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SHELF_REQUEST_INVALID",
                    "A new name or an existing category applies to exactly one shelf");
        }
        ShelfTarget target = new ShelfTarget(request.parentName(), request.name(), request.categoryId());
        return ShelfActionResponse.of(paths.stream()
                .map(p -> guarded(paths.size(), p, () -> suggestions.acceptShelf(p, target))).toList());
    }

    @Operation(summary = "Dismisses shelves for all their books",
            description = "Nothing is created; the same paths are not proposed again for those books.")
    @PostMapping(path = "/shelves/dismiss", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ShelfActionResponse dismissShelves(@RequestBody ShelfActionRequest request) {
        List<String> paths = paths(request);
        return ShelfActionResponse.of(paths.stream()
                .map(p -> guarded(paths.size(), p, () -> suggestions.dismissShelf(p))).toList());
    }

    @Operation(summary = "Never suggests shelves",
            description = "Dismisses the open suggestions and remembers the paths for the whole library.")
    @PostMapping(path = "/shelves/never", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ShelfActionResponse neverShelves(@RequestBody ShelfActionRequest request) {
        List<String> paths = paths(request);
        return ShelfActionResponse.of(paths.stream()
                .map(p -> guarded(paths.size(), p, () -> suggestions.neverShelf(p))).toList());
    }

    /**
     * One shelf of several that fails is reported in its own result and the others still run (each shelf commits on
     * its own); a request for a single shelf answers with the error itself.
     */
    private static ShelfResult guarded(int requested, String path, java.util.function.Supplier<ShelfResult> action) {
        try {
            return action.get();
        } catch (ApiException e) {
            if (requested == 1) {
                throw e;
            }
            return new ShelfResult(path, null, 0, e.getMessage());
        } catch (RuntimeException e) {
            // a failure of the store must not discard the shelves of this request that are already committed
            if (requested == 1) {
                throw e;
            }
            LOG.error("Shelf {} could not be processed", path, e);
            return new ShelfResult(path, null, 0, "The shelf could not be processed; try it again");
        }
    }

    private static List<String> paths(ShelfActionRequest request) {
        List<String> paths = request == null || request.paths() == null ? List.of()
                : request.paths().stream().distinct().toList();
        if (paths.isEmpty() || paths.size() > PATHS_MAX) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SHELF_REQUEST_INVALID",
                    "Name between 1 and " + PATHS_MAX + " shelves");
        }
        return paths;
    }

    private static void page(int limit, int max, int offset) {
        if (limit < 1 || limit > max || offset < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + max + " and the offset not negative");
        }
    }
}
