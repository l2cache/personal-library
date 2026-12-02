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
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.personallibrary.shared.SafeText;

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
 * the reason and the failed call; {@link #reidentify} runs the step again, in any state. Values the owner set are
 * never overwritten.
 */
@Service
public class IdentificationService {

    private static final Logger log = LoggerFactory.getLogger(IdentificationService.class);
    private static final Pattern JUNK_TITLE = Pattern.compile(
            "(?i)^\\s*(untitled.*|microsoft (word|powerpoint) - .*|.*\\.(docx?|indd|pdf|tex|qxd|pmd)\\s*)$");
    private static final int MAX_FAILURE_CHARS = 500;
    /** Reason recorded when the model answered without a title. */
    static final String NO_TITLE = "The model returned no title";

    private final BookRepository books;
    private final BookIdentifier identifier;
    private final PdfExtractor extractor;
    private final CacheDirectory cache;
    private final AuthorDirectory authors;
    private final LlmCallQueries calls;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    /** Books being identified in this process: a second identification of the same book is refused or skipped. */
    private final java.util.Set<UUID> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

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

    /** What the model said (or why it said nothing) in one run. */
    private record Attempt(IdentificationCandidate candidate, String failure, String emptyDetail, UUID callId) {
        boolean failed() {
            return failure != null;
        }
    }

    /**
     * Identifies a stored book that is not catalog-ready yet, or whose last identification fell back.
     *
     * @param local the extraction of the upload, or null to extract again from the stored PDF
     * @return the book as it is after the step (unchanged when it is identified already or another run is busy with
     *         it), empty when it no longer exists
     */
    Optional<Book> complete(UUID bookId, LocalExtraction local) {
        return Optional.ofNullable(execute(bookId, local, false, false)).map(IdentificationOutcome::book);
    }

    /**
     * Runs the identification again, whatever the state of the book (the owner's "Identify again"). The model is asked
     * for everything the owner did not set; the result is merged per field as USER, then the new model answer, then the
     * model's earlier answer, then the PDF properties, then the file name, so a worse or empty answer never erases a
     * good earlier one.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code BOOK_IDENTIFICATION_IN_PROGRESS} (409) while another
     *                      identification of this book is running
     */
    public IdentificationOutcome reidentify(BookId id) {
        IdentificationOutcome outcome = books.existsById(id.value()) ? execute(id.value(), null, true, true) : null;
        if (outcome == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No book with id " + id);
        }
        return outcome;
    }

    private IdentificationOutcome execute(UUID bookId, LocalExtraction known, boolean force, boolean failIfBusy) {
        if (!inFlight.add(bookId)) {
            if (failIfBusy) {
                throw new ApiException(HttpStatus.CONFLICT, "BOOK_IDENTIFICATION_IN_PROGRESS",
                        "The book is being identified right now");
            }
            return books.findById(bookId).map(b -> new IdentificationOutcome(b, IdentificationOutcome.Result.KEPT,
                    "Another identification of this book is running", null)).orElse(null);
        }
        try {
            UUID trace = TraceContext.current() != null ? TraceContext.current() : TraceContext.newTraceId();
            return TraceContext.run(trace, () -> run(bookId, known, trace, force));
        } finally {
            inFlight.remove(bookId);
        }
    }

    private IdentificationOutcome run(UUID bookId, LocalExtraction known, UUID trace, boolean force) {
        Book book = books.findById(bookId).orElse(null);
        if (book == null) {
            return null;
        }
        if (!force && !needsIdentification(book)) {
            return new IdentificationOutcome(book, IdentificationOutcome.Result.IDENTIFIED, null, null);
        }
        LocalExtraction local = known != null ? known : extractAgain(book);
        IdentificationCandidate supplied = suppliedBy(book);
        Attempt attempt = !force && !IdentificationMerge.needsModel(supplied)
                ? new Attempt(IdentificationCandidate.NONE, null, null, null)
                : ask(book, local, supplied, trace);
        // A concurrent change of the book (an owner correction) makes the save fail its version check; the model
        // answer is already paid for, so the transaction is repeated with a fresh read, never the model call.
        for (int tries = 1;; tries++) {
            try {
                return transaction.execute(tx -> apply(bookId, local, attempt, force));
            } catch (OptimisticLockingFailureException e) {
                if (tries >= 3) {
                    throw e;
                }
                log.info("Book {} changed while its identification was applied, applying again", bookId);
            }
        }
    }

    /**
     * Asks the model. An answer that is empty although the evidence is substantial is a failed attempt; it is made once
     * more before the run gives up. A vendor error is not repeated here (the model layer retried already).
     */
    private Attempt ask(Book book, LocalExtraction local, IdentificationCandidate supplied, UUID trace) {
        int attempts = local.hasSubstantialEvidence() ? 2 : 1;
        for (int i = 1; i <= attempts; i++) {
            try {
                IdentificationCandidate answer = identifier.identify(book.id(), book.originalFilename(),
                        book.pageCount(), local, supplied);
                if (!answer.isEmpty()) {
                    return new Attempt(answer, null, null, lastCall(book.id(), trace));
                }
                log.warn("The model returned an empty identification of book {} (attempt {} of {})", book.id(), i,
                        attempts);
            } catch (RuntimeException e) {
                log.warn("Identification of book {} failed: {}", book.id(), e.toString());
                return new Attempt(IdentificationCandidate.NONE, failure(e), null, lastCall(book.id(), trace));
            }
        }
        String detail = "its answer was empty" + (attempts > 1 ? " in " + attempts + " attempts" : "");
        return new Attempt(IdentificationCandidate.NONE, "The model returned nothing: " + detail, detail,
                lastCall(book.id(), trace));
    }

    /**
     * The short transaction: reads the book again so that edits made meanwhile are respected, merges, decides the
     * state and saves.
     *
     * <p>Rule of an identified book: the title is the owner's or the model's ({@link Identification#hasIdentifiedTitle}).
     * <ul>
     *   <li>owner gave title and authors: {@code SUPPLIED};</li>
     *   <li>the model answered and the merged title is the owner's or the model's: {@code IDENTIFIED};</li>
     *   <li>the model answered but no title came with it (authors only): its other values are applied, the book is
     *       {@code FALLBACK} with the reason "the model returned no title";</li>
     *   <li>the model failed or answered nothing: a book that was {@code IDENTIFIED} keeps its result (outcome
     *       {@code KEPT}), any other becomes {@code FALLBACK} with the reason.</li>
     * </ul>
     */
    private IdentificationOutcome apply(UUID bookId, LocalExtraction local, Attempt attempt, boolean force) {
        Book current = books.findById(bookId).orElse(null);
        if (current == null) {
            return null;
        }
        if (!force && !needsIdentification(current)) {
            return new IdentificationOutcome(current, IdentificationOutcome.Result.IDENTIFIED, null, null);
        }
        IdentificationCandidate supplied = suppliedBy(current);
        List<String> earlierAuthors = current.authorsSource() == FieldSource.MODEL ? authorNames(current) : List.of();
        IdentificationCandidate earlier = current.identification().with(FieldSource.MODEL, earlierAuthors);
        IdentificationMerge.Result merged = IdentificationMerge.merge(supplied, attempt.candidate().orElse(earlier),
                pdfCandidate(local), UploadService.stem(current.originalFilename()));

        boolean ownerComplete = !IdentificationMerge.needsModel(supplied);
        IdentificationState before = current.identificationStatus().state();
        boolean wasIdentified = before == IdentificationState.IDENTIFIED || before == IdentificationState.SUPPLIED;
        IdentificationStatus status;
        IdentificationOutcome.Result result;
        String message = null;
        if (ownerComplete) {
            status = new IdentificationStatus(IdentificationState.SUPPLIED, null,
                    attempt.callId() != null ? attempt.callId() : current.identificationStatus().callId());
            result = attempt.failed() ? IdentificationOutcome.Result.KEPT : IdentificationOutcome.Result.IDENTIFIED;
            message = attempt.failure();
        } else if (!attempt.failed() && merged.identification().hasIdentifiedTitle()) {
            status = new IdentificationStatus(IdentificationState.IDENTIFIED, null, attempt.callId());
            result = IdentificationOutcome.Result.IDENTIFIED;
        } else if (attempt.failed() && wasIdentified && merged.identification().hasIdentifiedTitle()) {
            status = current.identificationStatus();
            result = IdentificationOutcome.Result.KEPT;
            message = attempt.failure();
        } else {
            message = attempt.emptyDetail() != null ? NO_TITLE + ": " + attempt.emptyDetail()
                    : attempt.failed() ? attempt.failure() : NO_TITLE;
            status = new IdentificationStatus(IdentificationState.FALLBACK, message, attempt.callId());
            result = IdentificationOutcome.Result.FALLBACK;
        }
        boolean firstTime = !current.catalogReady();
        Book updated = current.withIdentification(merged.identification())
                .withAuthors(authors.resolve(merged.authors()), merged.authorsSource())
                .identified(status, Instant.now());
        books.save(updated);
        // save() returns the entity as it was built, with the indexing status read earlier; the row has the current one
        Book saved = books.findById(bookId).orElseThrow();
        events.publishEvent(new BookMetadataChanged(saved.bookId()));
        if (firstTime) {
            events.publishEvent(new BookCatalogued(saved.bookId(), saved.indexingMode()));
        }
        return new IdentificationOutcome(saved, result, message, attempt.callId());
    }

    private List<String> authorNames(Book book) {
        return authors.find(book.authors().stream().map(BookAuthor::authorId).toList()).stream()
                .map(Author::displayName).toList();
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
        return SafeText.cut(text, MAX_FAILURE_CHARS);
    }
}
