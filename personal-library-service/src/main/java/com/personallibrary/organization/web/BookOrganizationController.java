package com.personallibrary.organization.web;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.organization.BookTagging;
import com.personallibrary.organization.BookTagging.AssignedTag;
import com.personallibrary.organization.CategoryService;
import com.personallibrary.organization.CategoryService.AssignedCategory;
import com.personallibrary.organization.ReadingState;
import com.personallibrary.organization.ReadingStateService;
import com.personallibrary.organization.TagSource;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the owner organises about one book: reading state, tags, categories. */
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
    public record BookTagResponse(UUID id, String name, TagSource source, @Schema(nullable = true) Double confidence) {
        static BookTagResponse of(AssignedTag t) {
            return new BookTagResponse(t.id(), t.name(), t.source(), t.confidence());
        }
    }

    public record BookTagsResponse(List<BookTagResponse> tags) {
    }

    /** The names of the tags the book should show. */
    public record BookTagsRequest(List<String> names) {
    }

    public record BookCategoryResponse(UUID id, @Schema(nullable = true) UUID parentId, String name, TagSource source,
            @Schema(nullable = true) Double confidence) {
        static BookCategoryResponse of(AssignedCategory c) {
            return new BookCategoryResponse(c.id(), c.parentId(), c.name(), c.source(), c.confidence());
        }
    }

    public record BookCategoriesResponse(List<BookCategoryResponse> categories) {
    }

    public record BookCategoriesRequest(List<UUID> categoryIds) {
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
        return tagsResponse(tagging.tagsOf(new BookId(bookId)));
    }

    @Operation(summary = "Makes the given names the tags of the book",
            description = "Names not on the book become owner tags; tags left out are removed. A removed model tag is"
                    + " remembered as rejected and is not assigned again.")
    @PutMapping(path = "/tags", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    BookTagsResponse replaceTags(@PathVariable UUID bookId, @RequestBody BookTagsRequest request) {
        return tagsResponse(tagging.replace(new BookId(bookId), request.names()));
    }

    private static BookTagsResponse tagsResponse(List<AssignedTag> tags) {
        return new BookTagsResponse(tags.stream().map(BookTagResponse::of).toList());
    }

    @GetMapping(path = "/categories", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse categories(@PathVariable UUID bookId) {
        return categoriesResponse(categories.categoriesOf(new BookId(bookId)));
    }

    @Operation(summary = "Makes the given categories and subcategories the categories of the book")
    @PutMapping(path = "/categories", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    BookCategoriesResponse replaceCategories(@PathVariable UUID bookId, @RequestBody BookCategoriesRequest request) {
        Set<UUID> ids = new HashSet<>(request.categoryIds());
        return categoriesResponse(categories.replace(new BookId(bookId), ids));
    }

    private static BookCategoriesResponse categoriesResponse(List<AssignedCategory> categories) {
        return new BookCategoriesResponse(categories.stream().map(BookCategoryResponse::of).toList());
    }
}
