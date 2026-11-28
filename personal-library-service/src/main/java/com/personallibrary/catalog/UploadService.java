package com.personallibrary.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.catalog.LocalExtraction.Image;
import com.personallibrary.catalog.UploadRejectedException.Reason;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.model.TraceContext;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.BlobTooLargeException;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.DuplicateBlobException;
import com.personallibrary.storage.PdfBlobStore;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns an uploaded stream into a catalog-ready {@link Book}, in two transactions with the model call between them.
 * <ol>
 *   <li>The first transaction streams the PDF into a large object, inspects it from a local copy, extracts the
 *       properties, text and cover locally and writes the book (state {@code PENDING}, holding the best local
 *       identification), its authors, tags and cover images. Any rejection or failure rolls everything back,
 *       including the large object.</li>
 *   <li>{@link IdentificationService} then asks the model with no transaction open and applies the answer in a
 *       second, short transaction that also publishes {@link BookCatalogued}. When the owner supplied title and
 *       authors the model is skipped and the first transaction already finishes the book.</li>
 * </ol>
 * A failure of the model never undoes the upload: the book becomes catalog-ready with the state {@code FALLBACK}.
 */
@Service
public class UploadService {

    private final EligibilityPolicy policy;
    private final PdfBlobStore blobStore;
    private final CacheDirectory cache;
    private final BookRepository books;
    private final PdfExtractor extractor;
    private final IdentificationService identification;
    private final AuthorDirectory authors;
    private final TagDirectory tags;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;

    UploadService(EligibilityPolicy policy, PdfBlobStore blobStore, CacheDirectory cache, BookRepository books,
            PdfExtractor extractor, IdentificationService identification, AuthorDirectory authors, TagDirectory tags,
            JdbcClient jdbc, ApplicationEventPublisher events, PlatformTransactionManager transactionManager) {
        this.policy = policy;
        this.blobStore = blobStore;
        this.cache = cache;
        this.books = books;
        this.extractor = extractor;
        this.identification = identification;
        this.authors = authors;
        this.tags = tags;
        this.jdbc = jdbc;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** An upload without metadata: everything is identified by the model. */
    public Book upload(String filename, String contentType, long declaredSize, InputStream content)
            throws IOException {
        return upload(filename, contentType, declaredSize, content, UploadMetadata.NONE);
    }

    /**
     * @param contentType  declared content type of the part, may be null
     * @param declaredSize size announced by the container, or -1 when unknown
     * @throws UploadRejectedException when the file or the metadata is not acceptable
     */
    public Book upload(String filename, String contentType, long declaredSize, InputStream content,
            UploadMetadata metadata) throws IOException {
        metadata.validate(); // limits and malformed ranges are rejected before the file is stored
        policy.checkContentType(contentType);
        policy.checkSize(declaredSize);
        PushbackInputStream in = new PushbackInputStream(content, EligibilityPolicy.MAGIC.length);
        byte[] head = new byte[EligibilityPolicy.MAGIC.length];
        int read = in.readNBytes(head, 0, head.length);
        policy.checkMagic(head, read);
        in.unread(head, 0, read);

        try {
            return TraceContext.run(TraceContext.newTraceId(), () -> {
                Stored stored = transaction.execute(status -> store(filename, in, metadata));
                if (stored.book().catalogReady()) {
                    return stored.book();
                }
                return identification.complete(stored.book().id(), stored.local()).orElse(stored.book());
            });
        } catch (DuplicateBlobException e) {
            throw duplicate(e);
        } catch (BlobTooLargeException e) {
            throw policy.tooLarge();
        } catch (IoFailure e) {
            throw e.io;
        }
    }

    /** The book as stored by the first transaction and the extraction it was built from. */
    private record Stored(Book book, LocalExtraction local) {
    }

    private Stored store(String filename, InputStream in, UploadMetadata metadata) {
        BlobInfo blob = null;
        boolean stored = false;
        try {
            blob = blobStore.store(in, policy.maxBytes());
            int pages;
            LocalExtraction local;
            try (PdfLocalCopy copy = cache.openPdf(blob.id())) {
                pages = policy.inspect(copy.path());
                local = extractor.extract(copy.path());
            }
            List<PageRange> toc = metadata.tocRanges(pages);

            UUID bookId = Book.newId();
            String display = displayName(filename);
            IdentificationCandidate supplied = new IdentificationCandidate(metadata.title(), metadata.authors(),
                    null, null, null, null, null, null, null);
            // The best identification without the model; the second step improves on it.
            IdentificationMerge.Result localBest = IdentificationMerge.merge(supplied, IdentificationCandidate.NONE,
                    IdentificationService.pdfCandidate(local), stem(display));

            Set<BookTag> userTags = tags.resolve(metadata.tags(), TagSource.USER).stream().map(BookTag::byUser)
                    .collect(Collectors.toSet());
            Book book = Book.create(bookId, blob.id(), display, pages, localBest.identification(),
                    localBest.authorsSource(), authors.resolve(localBest.authors()), userTags, metadata.indexingMode(),
                    PageRange.format(toc));
            boolean skipModel = !IdentificationMerge.needsModel(supplied);
            if (skipModel) {
                book = book.identified(new IdentificationStatus(IdentificationState.SUPPLIED, null, null),
                        Instant.now());
            }
            book = books.save(book);
            saveImage(book.id(), "COVER", local.cover());
            saveImage(book.id(), "THUMB", local.thumbnail());
            if (skipModel) {
                events.publishEvent(new BookMetadataChanged(book.bookId()));
                events.publishEvent(new BookCatalogued(book.bookId(), book.indexingMode()));
            }
            stored = true;
            return new Stored(book, local);
        } catch (IOException e) {
            throw new IoFailure(e);
        } finally {
            if (!stored && blob != null) {
                cache.discardPdf(blob.id());
            }
        }
    }

    private void saveImage(UUID bookId, String kind, Image image) {
        if (image == null) {
            return;
        }
        jdbc.sql("""
                INSERT INTO book_image (id, book_id, kind, media_type, width, height, bytes)
                VALUES (:id, :book, :kind, :type, :width, :height, :data)""")
                .param("id", UUID.randomUUID()).param("book", bookId).param("kind", kind)
                .param("type", image.contentType())
                .param("width", image.width()).param("height", image.height()).param("data", image.data())
                .update();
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

    static String stem(String displayName) {
        String stem = displayName.replaceFirst("(?i)\\.pdf$", "").strip();
        return stem.isEmpty() ? displayName : stem;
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
