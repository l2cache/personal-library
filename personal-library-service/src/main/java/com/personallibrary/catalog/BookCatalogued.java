package com.personallibrary.catalog;

import com.personallibrary.shared.BookId;

/** Published (through the Modulith event publication registry) when a book became catalog-ready. */
public record BookCatalogued(BookId bookId, IndexingMode indexingMode) {
}
