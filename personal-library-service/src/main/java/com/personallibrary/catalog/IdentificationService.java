package com.personallibrary.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.model.LlmCallFilter;
import com.personallibrary.model.LlmCallQueries;
import com.personallibrary.model.LlmCallSummary;
import com.personallibrary.model.TraceContext;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The identification step of catalog-ready processing, in three parts so that no database transaction and no pooled
 * connection is held while the model works:
 * <ol>
 *   <li>read the stored book (and, when the local extraction is not at hand, extract again from the stored PDF);</li>
 *   <li>ask the model, without a transaction;</li>
 *   <li>one short transaction applies the result, makes the book catalog-ready and publishes
 *       {@link BookCatalogued}.</li>
 * </ol>
 * A model that cannot answer (no key, vendor error after retries, invalid output) does not fail the book: it becomes
 * catalog-ready with the best local identification and the state {@link IdentificationState#FALLBACK}, which records
 * the reason and the failed call; {@link #retry} runs the step again. Values the owner set are never overwritten.
 */
@Service
public class IdentificationService {

    private static final Logger log = LoggerFactory.getLogger(IdentificationService.class);
    private static final Pattern JUNK_TITLE = Pattern.compile(
            "(?i)^\\s*(untitled.*|microsoft (word|powerpoint) - .*|.*\\.(docx?|indd|pdf|tex|qxd|pmd)\\s*)$");
    private static final int MAX_FAILURE_CHARS = 500;

    private final BookRepository books;
    private final BookIdentifier identifier;
    private final PdfExtractor extractor;
    private final CacheDirectory cache;
    private final AuthorDirectory authors;
    private final LlmCallQueries calls;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;

    IdentificationService(BookRepository books, BookIdentifier identifier, PdfExtractor extractor,
            CacheDirectory cache, AuthorDirectory authors, LlmCallQueries calls, ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager) {
        this.books = books;
        this.identifier = identifier;
        this.extractor = extractor;
        this.cache = cache;
        this.authors = authors;
        this.calls = calls;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Identifies a stored book that is not catalog-ready yet, or whose last identification fell back.
     *
     * @param local the extraction of the upload, or null to extract again from the stored PDF
     * @return the book as it is after the step (unchanged when it is identified already), empty when it no longer
     *         exists
     */
    Optional<Book> complete(UUID bookId, LocalExtraction local) {
        UUID trace = TraceContext.current() != null ? TraceContext.current() : TraceContext.newTraceId();
        return TraceContext.run(trace, () -> run(bookId, local, trace));
    }

    private Optional<Book> run(UUID bookId, LocalExtraction known, UUID trace) {
        Optional<Book> found = books.findById(bookId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Book book = found.get();
        if (!needsIdentification(book)) {
            return Optional.of(book);
        }
        LocalExtraction local = known != null ? known : extractAgain(book);

        IdentificationCandidate supplied = suppliedBy(book);
        IdentificationCandidate fromModel = IdentificationCandidate.NONE;
        IdentificationStatus status;
        if (!IdentificationMerge.needsModel(supplied)) {
            status = new IdentificationStatus(IdentificationState.SUPPLIED, null, null);
        } else {
            try {
                fromModel = identifier.identify(bookId, book.originalFilename(), book.pageCount(), local, supplied);
                status = new IdentificationStatus(IdentificationState.IDENTIFIED, null, lastCall(bookId, trace));
            } catch (RuntimeException e) {
                log.warn("Identification of book {} failed, cataloguing it with local values: {}", bookId,
                        e.toString());
                status = new IdentificationStatus(IdentificationState.FALLBACK, failure(e),
                        lastCall(bookId, trace));
            }
        }
        IdentificationCandidate model = fromModel;
        IdentificationStatus result = status;
        return Optional.ofNullable(transaction.execute(tx -> apply(bookId, local, model, result)));
    }

    /** The short transaction: reads the book again so that edits made meanwhile are respected. */
    private Book apply(UUID bookId, LocalExtraction local, IdentificationCandidate fromModel,
            IdentificationStatus status) {
        Book current = books.findById(bookId).orElse(null);
        if (current == null) {
            return null;
        }
        if (!needsIdentification(current)) {
            return current; // finished by someone else meanwhile
        }
        IdentificationMerge.Result merged = IdentificationMerge.merge(suppliedBy(current), fromModel,
                pdfCandidate(local), UploadService.stem(current.originalFilename()));
        boolean firstTime = !current.catalogReady();
        Book updated = current.withIdentification(merged.identification())
                .withAuthors(authors.resolve(merged.authors()), merged.authorsSource())
                .identified(status, Instant.now());
        Book saved = books.save(updated);
        events.publishEvent(new BookMetadataChanged(saved.bookId()));
        if (firstTime) {
            events.publishEvent(new BookCatalogued(saved.bookId(), saved.indexingMode()));
        }
        return saved;
    }

    /**
     * Runs the identification again for a book whose last attempt fell back (or that is still pending).
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code BOOK_IDENTIFICATION_NOT_RETRYABLE} (409) when the
     *                      book is identified already
     */
    public void retry(BookId id) {
        Book book = books.findById(id.value()).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No book with id " + id));
        if (!needsIdentification(book)) {
            throw new ApiException(HttpStatus.CONFLICT, "BOOK_IDENTIFICATION_NOT_RETRYABLE",
                    "The book is identified already (" + book.identificationStatus().state() + ")");
        }
        complete(book.id(), null);
    }

    /** Ids of the books whose identification was never applied, oldest first. */
    List<UUID> pending() {
        return books.findAllByCatalogReadyAtIsNullOrderByCreatedAtAsc().stream().map(Book::id).toList();
    }

    private static boolean needsIdentification(Book book) {
        IdentificationState state = book.identificationStatus().state();
        return state == IdentificationState.PENDING || state == IdentificationState.FALLBACK;
    }

    /** The fields of the book that carry USER provenance: what processing must not change. */
    IdentificationCandidate suppliedBy(Book book) {
        Map<IdentField, Sourced> fields = book.identification().toMap();
        List<String> names = book.authorsSource() == FieldSource.USER
                ? authors.find(book.authors().stream().map(BookAuthor::authorId).toList()).stream()
                        .map(Author::displayName).toList()
                : List.of();
        return new IdentificationCandidate(user(fields, IdentField.TITLE), names,
                user(fields, IdentField.SUBTITLE), user(fields, IdentField.EDITION),
                user(fields, IdentField.PUBLISHER), user(fields, IdentField.YEAR), user(fields, IdentField.ISBN),
                user(fields, IdentField.LANGUAGE), user(fields, IdentField.DESCRIPTION));
    }

    @SuppressWarnings("unchecked")
    private static <T> T user(Map<IdentField, Sourced> fields, IdentField field) {
        Sourced sourced = fields.get(field);
        return sourced != null && sourced.source() == FieldSource.USER ? (T) sourced.value() : null;
    }

    static IdentificationCandidate pdfCandidate(LocalExtraction local) {
        String title = local.properties().title();
        if (title != null && JUNK_TITLE.matcher(title).matches()) {
            title = null;
        }
        return IdentificationRules.sanitize(new IdentificationCandidate(title,
                IdentificationMerge.splitAuthors(local.properties().author()), null, null, null, null, null, null,
                null));
    }

    private LocalExtraction extractAgain(Book book) {
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            return extractor.extract(copy.path());
        } catch (IOException e) {
            throw new UncheckedIOException("The PDF of book " + book.id() + " could not be read", e);
        }
    }

    /** The newest identification call of this book in this trace, or null when none was logged. */
    private UUID lastCall(UUID bookId, UUID trace) {
        try {
            LlmCallFilter filter = new LlmCallFilter(BookIdentifier.PURPOSE, null, null, null, null, bookId, null,
                    trace, null, null, null);
            return calls.list(filter, null, 1).items().stream().findFirst().map(LlmCallSummary::id).orElse(null);
        } catch (RuntimeException e) {
            log.warn("The call log could not be read for book {}: {}", bookId, e.toString());
            return null;
        }
    }

    private static String failure(RuntimeException e) {
        String text = e instanceof ApiException api ? api.code() + ": " + api.getMessage()
                : e.getClass().getSimpleName() + ": " + e.getMessage();
        return text.length() > MAX_FAILURE_CHARS ? text.substring(0, MAX_FAILURE_CHARS) : text;
    }
}
