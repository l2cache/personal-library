package com.personallibrary.organization.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.organization.BookTagging;
import com.personallibrary.organization.BookTagging.AssignedTag;
import com.personallibrary.organization.BookTagging.BookTagState;
import com.personallibrary.organization.BookTagging.RejectedTag;
import com.personallibrary.organization.CategoryService;
import com.personallibrary.organization.CategoryService.AssignedCategory;
import com.personallibrary.organization.CategoryService.BookCategoryState;
import com.personallibrary.organization.CategoryService.RejectedCategory;
import com.personallibrary.organization.ReadingState;
import com.personallibrary.organization.ReadingStateService;
import com.personallibrary.organization.TagSource;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the owner organises about one book: reading state, tags, categories. Tags and categories change by intent (add,
 * remove, restore), never by sending the whole list, so a screen that shows an out-of-date list cannot undo changes
 * made meanwhile.
 */
@RestController
@RequestMapping("/api/books/{bookId}")
class BookOrganizationController {

    public record ReadingStateResponse(boolean favorite, ReadingStatus readingStatus) {
        static ReadingStateResponse of(ReadingState s) {
            return new ReadingStateResponse(s.favorite(), s.readingStatus());
        }
    }

    /** A null component leaves that part as it is. */
    public record ReadingStatePatch(@Schema(nullable = true) Boolean favorite,
            @Schema(nullable = true) ReadingStatus readingStatus) {
    }

    /** {@code source} is USER when the owner attached the tag, MODEL when only the model did. */
    public record BookTagResponse(UUID id, String name, TagSource source, @Schema(nullable = true) Double confidence,
            @Schema(nullable = true, description = "The model call (in the call log) that decided this tag; null for"
                    + " owner tags") UUID llmCallId) {
        static BookTagResponse of(AssignedTag t) {
            return new BookTagResponse(t.id(), t.name(), t.source(), t.confidence(), t.llmCallId());
        }
    }

    /** A model tag the owner removed. */
    public record RejectedTagResponse(UUID id, String name) {
        static RejectedTagResponse of(RejectedTag t) {
            return new RejectedTagResponse(t.id(), t.name());
        }
    }

    /** The tags the book shows and the model tags the owner removed (they can be restored). */
    public record BookTagsResponse(List<BookTagResponse> tags, List<RejectedTagResponse> rejected) {
        static BookTagsResponse of(BookTagState state) {
            return new BookTagsResponse(state.tags().stream().map(BookTagResponse::of).toList(),
                    state.rejected().stream().map(RejectedTagResponse::of).toList());
        }
    }

    /** The tag to add, by name; a name that is not in the vocabulary yet creates the tag. */
    public record TagAddRequest(@Schema(nullable = true) String name) {
    }

    public record BookCategoryResponse(UUID id, @Schema(nullable = true) UUID parentId, String name, TagSource source,
            @Schema(nullable = true) Double confidence, @Schema(nullable = true) UUID llmCallId) {
        static BookCategoryResponse of(AssignedCategory c) {
            return new BookCategoryResponse(c.id(), c.parentId(), c.name(), c.source(), c.confidence(),
                    c.llmCallId());
        }
    }

    /** A model assignment the owner removed. */
    public record RejectedCategoryResponse(UUID id, @Schema(nullable = true) UUID parentId, String name) {
        static RejectedCategoryResponse of(RejectedCategory c) {
            return new RejectedCategoryResponse(c.id(), c.parentId(), c.name());
        }
    }

    /** The categories the book shows and the model assignments the owner removed (they can be restored). */
    public record BookCategoriesResponse(List<BookCategoryResponse> categories,
            List<RejectedCategoryResponse> rejected) {
        static BookCategoriesResponse of(BookCategoryState state) {
            return new BookCategoriesResponse(state.categories().stream().map(BookCategoryResponse::of).toList(),
                    state.rejected().stream().map(RejectedCategoryResponse::of).toList());
        }
    }

    private final ReadingStateService readingStates;
    private final BookTagging tagging;
    private final CategoryService categories;

    BookOrganizationController(ReadingStateService readingStates, BookTagging tagging, CategoryService categories) {
        this.readingStates = readingStates;
        this.tagging = tagging;
        this.categories = categories;
    }

    @GetMapping(path = "/reading-state", produces = MediaType.APPLICATION_JSON_VALUE)
    ReadingStateResponse readingState(@PathVariable UUID bookId) {
        return ReadingStateResponse.of(readingStates.get(new BookId(bookId)));
    }

    @Operation(summary = "Sets the favourite flag and/or the reading status")
    @PutMapping(path = "/reading-state", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ReadingStateResponse updateReadingState(@PathVariable UUID bookId, @RequestBody ReadingStatePatch patch) {
        return ReadingStateResponse.of(
                readingStates.update(new BookId(bookId), patch.favorite(), patch.readingStatus()));
    }

    @GetMapping(path = "/tags", produces = MediaType.APPLICATION_JSON_VALUE)
    BookTagsResponse tags(@PathVariable UUID bookId) {
        return BookTagsResponse.of(tagging.tagsOf(new BookId(bookId)));
    }

    @Operation(summary = "Adds a tag to the book",
            description = "Touches only this tag: the other tags of the book, including model tags and rejections, stay"
                    + " as they are. Adding a tag the book shows already changes nothing. Returns the tags of the book.")
    @PostMapping(path = "/tags", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    BookTagsResponse addTag(@PathVariable UUID bookId, @RequestBody TagAddRequest request) {
        return BookTagsResponse.of(tagging.add(new BookId(bookId), request.name()));
    }

    @Operation(summary = "Removes a tag from the book",
            description = "An owner tag is deleted; a model tag is remembered as rejected and is not assigned again"
                    + " until restored. A tag the book does not show is left as it is.")
    @DeleteMapping(path = "/tags/{tagId}", produces = MediaType.APPLICATION_JSON_VALUE)
    BookTagsResponse removeTag(@PathVariable UUID bookId, @PathVariable UUID tagId) {
        return BookTagsResponse.of(tagging.remove(new BookId(bookId), tagId));
    }

    @Operation(summary = "Takes back a model tag the owner removed")
    @PostMapping(path = "/tags/{tagId}/restore", produces = MediaType.APPLICATION_JSON_VALUE)
    BookTagsResponse restoreTag(@PathVariable UUID bookId, @PathVariable UUID tagId) {
        return BookTagsResponse.of(tagging.restore(new BookId(bookId), tagId));
    }

    @GetMapping(path = "/categories", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse categories(@PathVariable UUID bookId) {
        return BookCategoriesResponse.of(categories.categoriesOf(new BookId(bookId)));
    }

    @Operation(summary = "Assigns a category or subcategory to the book",
            description = "Touches only this category. Assigning a category the model proposed makes it the owner's."
                    + " Assigning one the book shows already changes nothing. Returns the categories of the book.")
    @PutMapping(path = "/categories/{categoryId}", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse assignCategory(@PathVariable UUID bookId, @PathVariable UUID categoryId) {
        return BookCategoriesResponse.of(categories.assign(new BookId(bookId), categoryId));
    }

    @Operation(summary = "Removes a category from the book",
            description = "An owner assignment is deleted; a model assignment is remembered as rejected and is not"
                    + " made again until restored.")
    @DeleteMapping(path = "/categories/{categoryId}", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse unassignCategory(@PathVariable UUID bookId, @PathVariable UUID categoryId) {
        return BookCategoriesResponse.of(categories.unassign(new BookId(bookId), categoryId));
    }

    @Operation(summary = "Takes back a model category assignment the owner removed")
    @PostMapping(path = "/categories/{categoryId}/restore", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse restoreCategory(@PathVariable UUID bookId, @PathVariable UUID categoryId) {
        return BookCategoriesResponse.of(categories.restore(new BookId(bookId), categoryId));
    }
}
