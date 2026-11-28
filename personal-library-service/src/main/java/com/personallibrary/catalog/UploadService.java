package com.personallibrary.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.time.Instant;
import java.util.Map;

import com.personallibrary.catalog.UploadRejectedException.Reason;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.BlobTooLargeException;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.DuplicateBlobException;
import com.personallibrary.storage.PdfBlobStore;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns an uploaded stream into a {@link Book}. The whole upload is one transaction: the PDF is streamed into a large
 * object, inspected from a local copy and the book row is written; any rejection rolls everything back, including the
 * large object.
 */
@Service
public class UploadService {

    private final EligibilityPolicy policy;
    private final PdfBlobStore blobStore;
    private final CacheDirectory cache;
    private final BookRepository books;
    private final TransactionTemplate transaction;

    UploadService(EligibilityPolicy policy, PdfBlobStore blobStore, CacheDirectory cache, BookRepository books,
            PlatformTransactionManager transactionManager) {
        this.policy = policy;
        this.blobStore = blobStore;
        this.cache = cache;
        this.books = books;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * @param contentType  declared content type of the part, may be null
     * @param declaredSize size announced by the container, or -1 when unknown
     * @throws UploadRejectedException when the file is not eligible
     */
    public Book upload(String filename, String contentType, long declaredSize, InputStream content)
            throws IOException {
        policy.checkContentType(contentType);
        policy.checkSize(declaredSize);
        PushbackInputStream in = new PushbackInputStream(content, EligibilityPolicy.MAGIC.length);
        byte[] head = new byte[EligibilityPolicy.MAGIC.length];
        int read = in.readNBytes(head, 0, head.length);
        policy.checkMagic(head, read);
        in.unread(head, 0, read);

        try {
            return transaction.execute(status -> store(filename, in));
        } catch (DuplicateBlobException e) {
            throw duplicate(e.existingId());
        } catch (DuplicateKeyException e) {
            // Concurrent identical upload committed between the duplicate check and the insert.
            throw new UploadRejectedException(Reason.DUPLICATE, "A PDF with identical content is already in the library");
        } catch (BlobTooLargeException e) {
            throw policy.tooLarge();
        } catch (IoFailure e) {
            throw e.io;
        }
    }

    private Book store(String filename, InputStream in) {
        BlobInfo blob = null;
        try {
            blob = blobStore.store(in, policy.maxBytes());
            int pages;
            try (PdfLocalCopy copy = cache.openPdf(blob.id())) {
                try {
                    pages = policy.inspect(copy.path());
                } catch (IOException e) {
                    throw EligibilityPolicy.notPdf();
                }
            }
            Book book = new Book(BookId.newId(), blob.id(), displayName(filename), pages, IndexingStatus.PENDING,
                    Instant.now());
            books.insert(book);
            return book;
        } catch (IOException e) {
            throw new IoFailure(e);
        } catch (RuntimeException e) {
            if (blob != null) {
                cache.discardPdf(blob.id());
            }
            throw e;
        }
    }

    private UploadRejectedException duplicate(java.util.UUID blobId) {
        Map<String, Object> properties = books.findByBlobId(blobId)
                .map(book -> Map.<String, Object>of("existingBookId", book.id().value().toString()))
                .orElse(Map.of());
        return new UploadRejectedException(Reason.DUPLICATE, "A PDF with identical content is already in the library",
                properties);
    }

    private static String displayName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "book.pdf";
        }
        String name = filename.replace('\\', '/');
        return name.substring(name.lastIndexOf('/') + 1);
    }

    /** Carries an I/O failure out of the transaction callback. */
    private static final class IoFailure extends RuntimeException {
        private final IOException io;

        IoFailure(IOException io) {
            super(io);
            this.io = io;
        }
    }
}
