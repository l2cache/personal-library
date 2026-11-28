package com.personallibrary.organization.web;

import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.catalog.CatalogSearch.BookCard;
import com.personallibrary.catalog.CatalogSearch.BookCardPage;
import com.personallibrary.catalog.CatalogSearch.Dangling;
import com.personallibrary.catalog.CatalogSort;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.organization.CollectionKind;
import com.personallibrary.organization.CollectionMembership;
import com.personallibrary.organization.CollectionService;
import com.personallibrary.organization.CollectionService.CollectionRef;
import com.personallibrary.organization.CollectionService.CollectionView;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Collections: manual (the owner's list) and smart (saved catalog criteria evaluated at read time). */
@RestController
class CollectionController {

    /**
     * The criteria of a smart collection, the same components as the parameters of {@code GET /api/books}. In a
     * request every component may be null or empty (it then does not filter).
     */
    public record CriteriaBody(@Schema(nullable = true) Integer version, @Schema(nullable = true) String text,
            @Schema(nullable = true) Set<UUID> authorIds, @Schema(nullable = true) Set<UUID> tagIds,
            @Schema(nullable = true) Set<UUID> categoryIds, @Schema(nullable = true) Set<ReadingStatus> readingStatuses,
            @Schema(nullable = true) Boolean favorite, @Schema(nullable = true) Set<String> languages,
            @Schema(nullable = true) Integer yearFrom, @Schema(nullable = true) Integer yearTo,
            @Schema(nullable = true) Set<IndexingStatus> indexingStatuses) {

        static CriteriaBody of(CatalogCriteria c) {
            return new CriteriaBody(c.version(), c.text(), c.authorIds(), c.tagIds(), c.categoryIds(),
                    c.readingStatuses(), c.favorite(), c.languages(), c.yearFrom(), c.yearTo(), c.indexingStatuses());
        }

        CatalogCriteria toCriteria() {
            return new CatalogCriteria(version, text, copy(authorIds), copy(tagIds), copy(categoryIds),
                    copy(readingStatuses), favorite, copy(languages), yearFrom, yearTo, copy(indexingStatuses));
        }

        private static <T> Set<T> copy(Set<T> values) {
            return values == null ? null : new HashSet<>(values);
        }
    }

    /** Ids in a smart collection's criteria that name something that was deleted; they are ignored. */
    public record CollectionDanglingResponse(List<UUID> authorIds, List<UUID> tagIds, List<UUID> categoryIds) {
        static CollectionDanglingResponse of(Dangling d) {
            return new CollectionDanglingResponse(List.copyOf(d.authorIds()), List.copyOf(d.tagIds()),
                    List.copyOf(d.categoryIds()));
        }
    }

    /** A collection with the number of books it holds now. */
    public record CollectionResponse(UUID id, String name, @Schema(nullable = true) String description,
            CollectionKind kind, @Schema(nullable = true) CriteriaBody criteria, long bookCount,
            CollectionDanglingResponse dangling, Instant createdAt, Instant updatedAt) {
        static CollectionResponse of(CollectionView v) {
            return new CollectionResponse(v.id(), v.name(), v.description(), v.kind(),
                    v.criteria() == null ? null : CriteriaBody.of(v.criteria()), v.bookCount(),
                    CollectionDanglingResponse.of(v.dangling()), v.createdAt(), v.updatedAt());
        }
    }

    public record CollectionListResponse(List<CollectionResponse> items) {
    }

    /** {@code criteria} is required for SMART and must be absent for MANUAL. */
    public record CollectionCreate(String name, @Schema(nullable = true) String description, CollectionKind kind,
            @Schema(nullable = true) CriteriaBody criteria) {
    }

    /** A null component leaves the field; an empty description clears it; criteria only for a smart collection. */
    public record CollectionPatch(@Schema(nullable = true) String name, @Schema(nullable = true) String description,
            @Schema(nullable = true) CriteriaBody criteria) {
    }

    /** Where to put the book (0 is first); without a position a new book goes last. */
    public record MembershipRequest(@Schema(nullable = true) Integer position) {
    }

    /** One page of the collection's books; {@code nextCursor} is null on the last page. */
    public record CollectionBooksResponse(List<BookCard> items, @Schema(nullable = true) String nextCursor,
            CollectionDanglingResponse dangling) {
        static CollectionBooksResponse of(BookCardPage page) {
            return new CollectionBooksResponse(page.items(), page.nextCursor(),
                    CollectionDanglingResponse.of(page.dangling()));
        }
    }

    public record CollectionRefResponse(UUID id, String name) {
        static CollectionRefResponse of(CollectionRef r) {
            return new CollectionRefResponse(r.id(), r.name());
        }
    }

    public record BookCollectionsResponse(List<CollectionRefResponse> items) {
    }

    private final CollectionService collections;
    private final CollectionMembership membership;

    CollectionController(CollectionService collections, CollectionMembership membership) {
        this.collections = collections;
        this.membership = membership;
    }

    @Operation(summary = "The collections by name, each with its current book count")
    @GetMapping(path = "/api/collections", produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionListResponse list(@RequestParam(name = "kind", required = false) CollectionKind kind) {
        return new CollectionListResponse(collections.list(kind).stream().map(CollectionResponse::of).toList());
    }

    @Operation(summary = "Creates a manual collection, or a smart one from catalog criteria",
            description = "A smart collection holds no books: it holds the criteria and its books are whatever they"
                    + " match when it is read. Criteria that filter nothing are refused (COLLECTION_INVALID).")
    @PostMapping(path = "/api/collections", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CollectionResponse> create(@RequestBody CollectionCreate request) {
        if (request.kind() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "COLLECTION_INVALID", "The kind is MANUAL or SMART");
        }
        CollectionView created;
        if (request.kind() == CollectionKind.SMART) {
            created = collections.createSmart(request.name(), request.description(),
                    request.criteria() == null ? null : request.criteria().toCriteria());
        } else {
            if (request.criteria() != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "COLLECTION_INVALID",
                        "A manual collection has no criteria");
            }
            created = collections.createManual(request.name(), request.description());
        }
        CollectionResponse body = CollectionResponse.of(created);
        return ResponseEntity.created(URI.create("/api/collections/" + body.id())).body(body);
    }

    @GetMapping(path = "/api/collections/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionResponse get(@PathVariable UUID id) {
        return CollectionResponse.of(collections.get(id));
    }

    @Operation(summary = "Renames, describes or (smart collections) changes the criteria")
    @PatchMapping(path = "/api/collections/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionResponse update(@PathVariable UUID id, @RequestBody CollectionPatch patch) {
        return CollectionResponse.of(collections.update(id, patch.name(), patch.description(),
                patch.criteria() == null ? null : patch.criteria().toCriteria()));
    }

    @Operation(summary = "Deletes the collection; its books stay in the library")
    @DeleteMapping("/api/collections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        collections.delete(id);
    }

    @Operation(summary = "The books of the collection, one page at a time",
            description = "A manual collection is in the owner's order and ignores sort. A smart collection is"
                    + " evaluated now by the catalog search (sort as in GET /api/books); dangling lists references"
                    + " of its criteria that no longer exist.")
    @GetMapping(path = "/api/collections/{id}/books", produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionBooksResponse books(@PathVariable UUID id,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "" + CatalogSearch.DEFAULT_PAGE_SIZE) int limit,
            @RequestParam(name = "sort", required = false) CatalogSort sort) {
        return CollectionBooksResponse.of(membership.page(id, sort, cursor, limit));
    }

    @Operation(summary = "Puts a book into a manual collection, or moves it inside",
            description = "Idempotent. Without a body or position a new book goes last and a member stays where it"
                    + " is. 409 COLLECTION_NOT_MANUAL for a smart collection.")
    @PutMapping(path = "/api/collections/{id}/books/{bookId}", produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionResponse add(@PathVariable UUID id, @PathVariable UUID bookId,
            @RequestBody(required = false) MembershipRequest request) {
        return CollectionResponse.of(collections.add(id, new BookId(bookId),
                request == null ? null : request.position()));
    }

    @Operation(summary = "Takes a book out of a manual collection")
    @DeleteMapping(path = "/api/collections/{id}/books/{bookId}", produces = MediaType.APPLICATION_JSON_VALUE)
    CollectionResponse remove(@PathVariable UUID id, @PathVariable UUID bookId) {
        return CollectionResponse.of(collections.remove(id, new BookId(bookId)));
    }

    @Operation(summary = "The manual collections that hold the book")
    @GetMapping(path = "/api/books/{bookId}/collections", produces = MediaType.APPLICATION_JSON_VALUE)
    BookCollectionsResponse ofBook(@PathVariable UUID bookId) {
        return new BookCollectionsResponse(
                collections.collectionsOf(new BookId(bookId)).stream().map(CollectionRefResponse::of).toList());
    }
}
