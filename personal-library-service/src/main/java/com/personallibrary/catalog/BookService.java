package com.personallibrary.catalog;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.PdfBlobStore;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Read access to books together with the file information of their PDFs. */
@Service
public class BookService {

    /** A book with the size and SHA-256 of its stored PDF. */
    public record BookWithFile(Book book, BlobInfo file) {
    }

    private final BookRepository books;
    private final PdfBlobStore blobStore;

    BookService(BookRepository books, PdfBlobStore blobStore) {
        this.books = books;
        this.blobStore = blobStore;
    }

    public List<BookWithFile> list() {
        List<Book> all = books.findAllByOrderByCreatedAtDescIdDesc();
        Map<UUID, BlobInfo> files = blobStore.findAll(all.stream().map(Book::pdfBlobId).toList());
        return all.stream().map(book -> new BookWithFile(book, files.get(book.pdfBlobId()))).toList();
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookWithFile get(BookId id) {
        Book book = books.findById(id.value()).orElseThrow(() -> notFound(id));
        BlobInfo file = blobStore.find(book.pdfBlobId())
                .orElseThrow(() -> new IllegalStateException("Book " + id + " has no stored PDF"));
        return new BookWithFile(book, file);
    }

    /** Streams a range of the book's PDF; see {@link PdfBlobStore#read(UUID, long, long, java.io.OutputStream)}. */
    public void readFile(Book book, long offset, long length, java.io.OutputStream out) throws java.io.IOException {
        blobStore.read(book.pdfBlobId(), offset, length, out);
    }

    private static ApiException notFound(BookId id) {
        return new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No book with id " + id);
    }
}
