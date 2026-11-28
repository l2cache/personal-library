package com.personallibrary.catalog.web;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService.BookWithFile;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.storage.BlobInfo;

/** A book as the API presents it. */
public record BookDetail(UUID id, String originalFilename, int pageCount, long sizeBytes, String sha256,
        IndexingStatus indexingStatus, Instant createdAt) {

    static BookDetail of(BookWithFile entry) {
        Book book = entry.book();
        BlobInfo file = entry.file();
        return new BookDetail(book.id().value(), book.originalFilename(), book.pageCount(), file.sizeBytes(),
                file.sha256(), book.indexingStatus(), book.createdAt());
    }
}
