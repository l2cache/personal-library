package com.personallibrary.catalog;

import com.personallibrary.shared.BookId;

/**
 * Published synchronously by {@link BookCardProjector} after it wrote the {@code book_card} row of a book. Modules
 * that contribute facets to the card (see {@link BookCardFacets}) react by writing theirs, so a card never lacks them.
 */
public record BookCardRefreshed(BookId bookId) {
}
