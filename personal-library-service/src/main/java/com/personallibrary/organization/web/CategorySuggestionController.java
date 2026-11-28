package com.personallibrary.organization.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CategorySuggestions;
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
}
