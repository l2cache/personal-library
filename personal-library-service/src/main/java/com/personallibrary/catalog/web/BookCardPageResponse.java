package com.personallibrary.catalog.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.CatalogSearch.BookCardPage;
import com.personallibrary.catalog.CatalogSearch.Dangling;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One page of the catalog grid.
 *
 * @param nextCursor opaque position of the following page, null on the last page; valid only for the same criteria
 *                   and sort ({@code CURSOR_MISMATCH} otherwise)
 * @param dangling   ids in the request that refer to authors, tags or categories that no longer exist; the search
 *                   ignored them
 */
public record BookCardPageResponse(List<BookCardResponse> items, @Schema(nullable = true) String nextCursor,
        DanglingResponse dangling) {

    /** Ids of the criteria that name something that was deleted. */
    public record DanglingResponse(List<UUID> authorIds, List<UUID> tagIds, List<UUID> categoryIds) {
        static DanglingResponse of(Dangling d) {
            return new DanglingResponse(List.copyOf(d.authorIds()), List.copyOf(d.tagIds()),
                    List.copyOf(d.categoryIds()));
        }
    }

    static BookCardPageResponse of(BookCardPage page) {
        return new BookCardPageResponse(page.items().stream().map(BookCardResponse::of).toList(), page.nextCursor(),
                DanglingResponse.of(page.dangling()));
    }
}
