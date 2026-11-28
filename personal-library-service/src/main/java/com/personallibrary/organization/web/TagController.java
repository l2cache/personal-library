package com.personallibrary.organization.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.TagService;
import com.personallibrary.organization.TagService.TagPage;
import com.personallibrary.organization.TagService.TagView;
import com.personallibrary.organization.TagSource;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tags")
class TagController {

    /** A tag of the vocabulary; {@code origin} says who introduced the label, {@code bookCount} how many books show it. */
    public record TagResponse(UUID id, String name, @Schema(nullable = true) String description, TagSource origin,
            long bookCount) {
        static TagResponse of(TagView t) {
            return new TagResponse(t.id(), t.name(), t.description(), t.origin(), t.bookCount());
        }
    }

    /** One page of tags by name; {@code nextCursor} is null on the last page. */
    public record TagListResponse(List<TagResponse> items, @Schema(nullable = true) String nextCursor) {
    }

    public record TagCreate(String name, @Schema(nullable = true) String description) {
    }

    /** A null component leaves the field; an empty description clears it. */
    public record TagPatch(@Schema(nullable = true) String name, @Schema(nullable = true) String description) {
    }

    private final TagService tags;

    TagController(TagService tags) {
        this.tags = tags;
    }

    @Operation(summary = "The tag vocabulary by name, one page at a time",
            description = "q narrows it to names that contain or resemble the text. With id, the tags with those ids"
                    + " (at most 50, those that exist) are returned instead, without paging: how a client shows the"
                    + " names of ids it holds.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    TagListResponse list(@RequestParam(name = "q", required = false) String text,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "" + TagService.DEFAULT_PAGE_SIZE) int limit,
            @RequestParam(name = "id", required = false) List<UUID> ids) {
        if (ids != null && !ids.isEmpty()) {
            return new TagListResponse(tags.byIds(ids).stream().map(TagResponse::of).toList(), null);
        }
        TagPage page = tags.list(text, cursor, limit);
        return new TagListResponse(page.items().stream().map(TagResponse::of).toList(), page.nextCursor());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TagResponse> create(@RequestBody TagCreate request) {
        TagResponse created = TagResponse.of(tags.create(request.name(), request.description()));
        return ResponseEntity.created(URI.create("/api/tags/" + created.id())).body(created);
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    TagResponse get(@PathVariable UUID id) {
        return TagResponse.of(tags.get(id));
    }

    @Operation(summary = "Renames and/or describes a tag",
            description = "Renaming onto the name of another tag (case, accents and spacing ignored) merges the two:"
                    + " the other tag survives with its books, provenance and rejections combined, and is the one"
                    + " returned (its id differs from the path).")
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    TagResponse update(@PathVariable UUID id, @RequestBody TagPatch patch) {
        return TagResponse.of(tags.update(id, patch.name(), patch.description()));
    }

    @Operation(summary = "Deletes the tag and removes it from every book")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        tags.delete(id);
    }
}
