package com.personallibrary.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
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
 * Turns an uploaded stream into a catalog-ready {@link Book}. The whole upload is one transaction: the PDF is streamed
 * into a large object, inspected from a local copy, processed locally (properties, text, cover), identified by the
 * model when title and authors were not supplied, and the book row, authors, tags and cover images are written; any
 * rejection or failure rolls everything back, including the large object. The {@link BookCatalogued} event is
 * published in the same transaction, so the event publication registry holds it exactly when the book exists.
 */
@Service
public class UploadService {

    private static final Pattern JUNK_TITLE = Pattern.compile(
            "(?i)^\\s*(untitled.*|microsoft (word|powerpoint) - .*|.*\\.(docx?|indd|pdf|tex|qxd|pmd)\\s*)$");

    private final EligibilityPolicy policy;
    private final PdfBlobStore blobStore;
    private final CacheDirectory cache;
    private final BookRepository books;
    private final PdfExtractor extractor;
    private final BookIdentifier identifier;
    private final AuthorDirectory authors;
    private final TagDirectory tags;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    /** Runs the model call outside the upload transaction; see {@link #identify}. */
    private final TransactionTemplate outsideTransaction;

    UploadService(EligibilityPolicy policy, PdfBlobStore blobStore, CacheDirectory cache, BookRepository books,
            PdfExtractor extractor, BookIdentifier identifier, AuthorDirectory authors, TagDirectory tags,
            JdbcClient jdbc, ApplicationEventPublisher events, PlatformTransactionManager transactionManager) {
        this.policy = policy;
        this.blobStore = blobStore;
        this.cache = cache;
        this.books = books;
        this.extractor = extractor;
        this.identifier = identifier;
        this.authors = authors;
        this.tags = tags;
        this.jdbc = jdbc;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
        this.outsideTransaction = new TransactionTemplate(transactionManager,
                new org.springframework.transaction.support.DefaultTransactionDefinition(
                        org.springframework.transaction.TransactionDefinition.PROPAGATION_NOT_SUPPORTED));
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
     * @throws com.personallibrary.model.ModelException when the model call of the identification fails
     */
    public Book upload(String filename, String contentType, long declaredSize, InputStream content,
            UploadMetadata metadata) throws IOException {
        metadata.tocRanges(); // malformed ranges are rejected before the file is stored
        policy.checkContentType(contentType);
        policy.checkSize(declaredSize);
        PushbackInputStream in = new PushbackInputStream(content, EligibilityPolicy.MAGIC.length);
        byte[] head = new byte[EligibilityPolicy.MAGIC.length];
        int read = in.readNBytes(head, 0, head.length);
        policy.checkMagic(head, read);
        in.unread(head, 0, read);

        try {
            return TraceContext.run(TraceContext.newTraceId(),
                    () -> transaction.execute(status -> store(filename, in, metadata)));
        } catch (DuplicateBlobException e) {
            throw duplicate(e);
        } catch (BlobTooLargeException e) {
            throw policy.tooLarge();
        } catch (IoFailure e) {
            throw e.io;
        }
    }

    private Book store(String filename, InputStream in, UploadMetadata metadata) {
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
            IdentificationCandidate fromModel = IdentificationMerge.needsModel(supplied)
                    ? identify(bookId, display, pages, local, supplied)
                    : IdentificationCandidate.NONE;
            IdentificationMerge.Result merged = IdentificationMerge.merge(supplied, fromModel, pdfCandidate(local),
                    stem(display));

            Set<BookTag> userTags = tags.resolve(metadata.tags(), TagSource.USER).stream().map(BookTag::byUser)
                    .collect(Collectors.toSet());
            Book book = books.save(Book.create(bookId, blob.id(), display, pages, merged.identification(),
                    merged.authorsSource(), authors.resolve(merged.authors()), userTags, metadata.indexingMode(),
                    PageRange.format(toc), Instant.now()));
            saveImage(book.id(), "COVER", local.cover());
            saveImage(book.id(), "THUMBNAIL", local.thumbnail());
            events.publishEvent(new BookCatalogued(book.bookId(), book.indexingMode()));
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

    /**
     * The model layer logs every call in its own transaction and refers to the prompt revision, which it writes in
     * the transaction of its caller. Called inside the upload transaction the revision would not be committed yet
     * and the call-log row would violate its foreign key, so the call runs with the upload transaction suspended.
     */
    private IdentificationCandidate identify(UUID bookId, String filename, int pages, LocalExtraction local,
            IdentificationCandidate supplied) {
        return outsideTransaction.execute(status -> identifier.identify(bookId, filename, pages, local, supplied));
    }

    private void saveImage(UUID bookId, String kind, Image image) {
        if (image == null) {
            return;
        }
        jdbc.sql("""
                INSERT INTO book_image (book_id, kind, content_type, width, height, data)
                VALUES (:book, :kind, :type, :width, :height, :data)""")
                .param("book", bookId).param("kind", kind).param("type", image.contentType())
                .param("width", image.width()).param("height", image.height()).param("data", image.data())
                .update();
    }

    private static IdentificationCandidate pdfCandidate(LocalExtraction local) {
        String title = local.properties().title();
        if (title != null && JUNK_TITLE.matcher(title).matches()) {
            title = null;
        }
        return new IdentificationCandidate(title, IdentificationMerge.splitAuthors(local.properties().author()),
                null, null, null, null, null, null, null);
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
