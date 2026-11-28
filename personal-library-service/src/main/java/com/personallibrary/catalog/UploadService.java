package com.personallibrary.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.UploadRejectedException.Reason;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.BlobTooLargeException;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.DuplicateBlobException;
import com.personallibrary.storage.PdfBlobStore;
import com.personallibrary.storage.PdfLocalCopy;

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
            throw duplicate(e);
        } catch (BlobTooLargeException e) {
            throw policy.tooLarge();
        } catch (IoFailure e) {
            throw e.io;
        }
    }

    private Book store(String filename, InputStream in) {
        BlobInfo blob = null;
        boolean stored = false;
        try {
            blob = blobStore.store(in, policy.maxBytes());
            int pages;
            try (PdfLocalCopy copy = cache.openPdf(blob.id())) {
                pages = policy.inspect(copy.path());
            }
            Book book = books.save(Book.create(blob.id(), displayName(filename), pages));
            stored = true;
            return book;
        } catch (IOException e) {
            throw new IoFailure(e);
        } finally {
            if (!stored && blob != null) {
                cache.discardPdf(blob.id());
            }
        }
    }

    /** Looks the existing book up after the failed transaction rolled back, so a lost race is reported like any other duplicate. */
    private UploadRejectedException duplicate(DuplicateBlobException e) {
        UUID blobId = e.existingId() != null ? e.existingId()
                : blobStore.findBySha256(e.sha256()).map(BlobInfo::id).orElse(null);
        Map<String, Object> properties = blobId == null ? Map.of()
                : books.findByPdfBlobId(blobId)
                        .map(book -> Map.<String, Object>of("existingBookId", book.id().toString()))
                        .orElse(Map.of());
        return new UploadRejectedException(Reason.DUPLICATE, "A PDF with identical content is already in the library",
                properties);
    }

    static String displayName(String filename) {
        String name = filename == null ? "" : filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        return name.isEmpty() ? "book.pdf" : name;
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
