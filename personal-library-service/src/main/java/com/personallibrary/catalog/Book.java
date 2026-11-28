package com.personallibrary.catalog;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.shared.BookId;

/**
 * A book on the shelf: its stored PDF ({@code pdfBlobId} refers to the storage module), original file name and page
 * count.
 */
public record Book(BookId id, UUID pdfBlobId, String originalFilename, int pageCount,
        IndexingStatus indexingStatus, Instant createdAt) {
}
