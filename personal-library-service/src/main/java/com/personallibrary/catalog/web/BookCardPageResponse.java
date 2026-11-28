package com.personallibrary.catalog.web;

import java.util.List;

import com.personallibrary.catalog.CatalogSearch.BookCardPage;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One page of the catalog grid, newest book first.
 *
 * @param nextCursor opaque position of the following page, null on the last page
 */
public record BookCardPageResponse(List<BookCardResponse> items, @Schema(nullable = true) String nextCursor) {

    static BookCardPageResponse of(BookCardPage page) {
        return new BookCardPageResponse(page.items().stream().map(BookCardResponse::of).toList(), page.nextCursor());
    }
}
