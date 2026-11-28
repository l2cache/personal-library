package com.personallibrary.organization;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.catalog.ReadingStatus;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/**
 * The owner's state of one book: favourite and where they stand with it. The id is the book's id (the table
 * {@code reading_state} has one row per book, created on the first change; a book without a row is unread and not
 * a favourite).
 */
public record ReadingState(
        @Id UUID bookId,
        @Version Long version,
        boolean favorite,
        ReadingStatus readingStatus,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static ReadingState initial(UUID bookId) {
        return new ReadingState(bookId, null, false, ReadingStatus.UNREAD, null, null);
    }

    public ReadingState with(Boolean favorite, ReadingStatus status) {
        return new ReadingState(bookId, version, favorite != null ? favorite : this.favorite,
                status != null ? status : readingStatus, createdAt, updatedAt);
    }
}
