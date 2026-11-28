package com.personallibrary.catalog;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/**
 * A book on the shelf: its stored PDF ({@code pdfBlobId} refers to the storage module), original file name and page
 * count. Aggregate root persisted by Spring Data JDBC; see {@code shared/JdbcConfiguration} for the id and version
 * conventions.
 */
public record Book(
        @Id UUID id,
        @Version Long version,
        UUID pdfBlobId,
        String originalFilename,
        int pageCount,
        IndexingStatus indexingStatus,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    /** A new, not yet persisted book. */
    public static Book create(UUID pdfBlobId, String originalFilename, int pageCount) {
        return new Book(UuidV7.generate(), null, pdfBlobId, originalFilename, pageCount, IndexingStatus.PENDING,
                null, null);
    }

    public BookId bookId() {
        return new BookId(id);
    }
}
