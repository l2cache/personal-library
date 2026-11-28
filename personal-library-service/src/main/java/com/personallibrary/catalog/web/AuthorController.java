package com.personallibrary.catalog.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.AuthorBrowse;
import com.personallibrary.catalog.AuthorBrowse.AuthorPage;
import com.personallibrary.catalog.AuthorBrowse.AuthorSummary;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/authors")
class AuthorController {

    /** An author with the number of catalog-ready books. */
    public record AuthorResponse(UUID id, String displayName, String sortName, long bookCount) {
        static AuthorResponse of(AuthorSummary a) {
            return new AuthorResponse(a.id(), a.displayName(), a.sortName(), a.bookCount());
        }
    }

    /** One page of authors by sort name; {@code nextCursor} is null on the last page. */
    public record AuthorPageResponse(List<AuthorResponse> items, @Schema(nullable = true) String nextCursor) {
    }

    private final AuthorBrowse authors;

    AuthorController(AuthorBrowse authors) {
        this.authors = authors;
    }

    @Operation(summary = "Authors of catalog-ready books with their book counts, by sort name",
            description = "q narrows by name. With id, the authors with those ids (at most 50) are returned instead,"
                    + " without paging: how a client shows the names of ids it holds.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    AuthorPageResponse list(@RequestParam(name = "q", required = false) String text,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "" + AuthorBrowse.DEFAULT_PAGE_SIZE) int limit,
            @RequestParam(name = "id", required = false) List<UUID> ids) {
        if (ids != null && !ids.isEmpty()) {
            return new AuthorPageResponse(authors.byIds(ids).stream().map(AuthorResponse::of).toList(), null);
        }
        AuthorPage page = authors.list(text, cursor, limit);
        return new AuthorPageResponse(page.items().stream().map(AuthorResponse::of).toList(), page.nextCursor());
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    AuthorResponse get(@PathVariable UUID id) {
        return AuthorResponse.of(authors.get(id));
    }
}
