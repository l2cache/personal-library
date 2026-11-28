package com.personallibrary.catalog;

import com.personallibrary.shared.BookId;

/**
 * Published in the transaction that changes what the catalog grid shows of a book (identification applied, metadata
 * corrected, indexing status changed); {@link BookCardProjector} then refreshes the {@code book_card} row.
 */
public record BookMetadataChanged(BookId bookId) {
}
