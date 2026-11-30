package com.personallibrary.catalog;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.PdfBlobStore;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read access to books and correction of their metadata. */
@Service
public class BookService {

    /** A book with the size and SHA-256 of its stored PDF. */
    public record BookWithFile(Book book, BlobInfo file) {
    }

    /** Everything about one book: the aggregate, its file, authors resolved, cover presence. */
    public record BookView(Book book, BlobInfo file, List<Author> authors, boolean hasCover,
            QuestionReadiness questions, Instant discoveryReadyAt,
            Integer discoveryGaps, Integer discoverySkipped, Integer discoveryParts) {
    }

    /** An encoded cover image; {@code id} identifies its immutable bytes and serves as the ETag. */
    public record CoverImage(UUID id, String contentType, byte[] data) {
    }

    /** The two stored sizes: the cover (at most 600 x 1200 px) and its thumbnail (at most 200 x 400 px). */
    public enum CoverSize {
        FULL("COVER"), THUMB("THUMB");

        private final String kind;

        CoverSize(String kind) {
            this.kind = kind;
        }
    }

    private final BookRepository books;
    private final PdfBlobStore blobStore;
    private final AuthorDirectory authors;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    BookService(BookRepository books, PdfBlobStore blobStore, AuthorDirectory authors,
            JdbcClient jdbc, ApplicationEventPublisher events) {
        this.books = books;
        this.blobStore = blobStore;
        this.authors = authors;
        this.jdbc = jdbc;
        this.events = events;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public void requireExists(BookId id) {
        if (!books.existsById(id.value())) {
            throw notFound(id);
        }
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookWithFile get(BookId id) {
        Book book = books.findById(id.value()).orElseThrow(() -> notFound(id));
        BlobInfo file = blobStore.find(book.pdfBlobId())
                .orElseThrow(() -> new IllegalStateException("Book " + id + " has no stored PDF"));
        return new BookWithFile(book, file);
    }

    /** The view of a book that was just read or written, with its file. */
    public BookView view(Book book) {
        BlobInfo file = blobStore.find(book.pdfBlobId())
                .orElseThrow(() -> new IllegalStateException("Book " + book.id() + " has no stored PDF"));
        return view(new BookWithFile(book, file));
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookView view(BookId id) {
        return view(get(id));
    }

    /**
     * Corrects metadata; every field that is set becomes {@code USER} provenance. An empty author list clears the
     * authors together with their provenance.
     *
     * @param expectedVersion the version the client saw ({@code If-Match}), null to skip the check
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code BOOK_INVALID_METADATA} (400),
     *                      {@code BOOK_VERSION_CONFLICT} (412) when the book changed since {@code expectedVersion},
     *                      {@code BOOK_CONFLICT} (409) when it changed while this correction was applied
     */
    @Transactional
    public BookView update(BookId id, BookPatch patch, Long expectedVersion) {
        BookWithFile entry = get(id);
        Book book = entry.book();
        if (expectedVersion != null && !expectedVersion.equals(book.version())) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "BOOK_VERSION_CONFLICT",
                    "The book was changed since you loaded it (version " + book.version() + ")");
        }

        Map<IdentField, Sourced> fields = new EnumMap<>(book.identification().toMap());
        change(fields, IdentField.TITLE, patch.title(), false);
        change(fields, IdentField.SUBTITLE, patch.subtitle(), true);
        change(fields, IdentField.EDITION, patch.edition(), true);
        change(fields, IdentField.PUBLISHER, patch.publisher(), true);
        change(fields, IdentField.ISBN, patch.isbn(), true);
        change(fields, IdentField.LANGUAGE, patch.language(), true);
        change(fields, IdentField.DESCRIPTION, patch.description(), true);
        if (patch.publicationYear() != null) {
            int year = patch.publicationYear();
            fields.put(IdentField.YEAR, year <= 0 ? new Sourced(null, null)
                    : new Sourced(IdentificationRules.checkedYear(year, BookService::invalid), FieldSource.USER));
        }
        Book updated = book.withIdentification(Identification.of(fields));

        if (patch.authors() != null) {
            List<String> names = names(patch.authors(), IdentificationRules.AUTHORS_MAX,
                    IdentificationRules.NAME_MAX, "authors", "An author name");
            updated = updated.withAuthors(authors.resolve(names), FieldSource.USER);
        }
        try {
            books.save(updated);
        } catch (OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "BOOK_CONFLICT",
                    "The book was changed by someone else while it was being corrected; load it again");
        }
        events.publishEvent(new BookMetadataChanged(id));
        return view(id);
    }

    private static List<String> names(List<String> values, int maxCount, int maxLength, String what, String one) {
        List<String> names = values.stream().filter(n -> n != null && !n.isBlank()).map(String::strip).toList();
        IdentificationRules.checkCount(names.size(), maxCount, what, BookService::invalid);
        names.forEach(n -> IdentificationRules.checkedName(n, maxLength, one, BookService::invalid));
        return names;
    }

    /** The cover or its thumbnail; empty when the first page could not be rendered. */
    public Optional<CoverImage> cover(BookId id, CoverSize size) {
        if (!books.existsById(id.value())) {
            throw notFound(id);
        }
        return jdbc.sql("SELECT id, media_type, bytes FROM book_image WHERE book_id = :id AND kind = :kind")
                .param("id", id.value()).param("kind", size.kind)
                .query((rs, row) -> new CoverImage(rs.getObject("id", UUID.class), rs.getString("media_type"),
                        rs.getBytes("bytes")))
                .optional();
    }

    /** Streams a range of the book's PDF; see {@link PdfBlobStore#read(UUID, long, long, java.io.OutputStream)}. */
    public void readFile(Book book, long offset, long length, java.io.OutputStream out) throws java.io.IOException {
        blobStore.read(book.pdfBlobId(), offset, length, out);
    }

    private BookView view(BookWithFile entry) {
        Book book = entry.book();
        List<Author> bookAuthors = authors.find(book.authors().stream().map(BookAuthor::authorId).toList());
        boolean hasCover = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_image WHERE book_id = :id AND kind = 'COVER')")
                .param("id", book.id()).query(Boolean.class).single();
        QuestionReadiness questions = jdbc.sql("SELECT space_key, ready_at, empty FROM book_question_readiness WHERE book_id = :id")
                .param("id", book.id()).query((rs, n) -> QuestionReadiness.of(rs.getString("space_key"),
                        rs.getObject("ready_at", java.time.OffsetDateTime.class), rs.getBoolean("empty")))
                .optional().orElse(null);
        Object[] discovery = jdbc.sql("SELECT ready_at, gaps, skipped, parts FROM book_discovery_readiness WHERE book_id = :id")
                .param("id", book.id()).query((rs, n) -> new Object[] {
                        rs.getObject("ready_at", java.time.OffsetDateTime.class).toInstant(), rs.getInt("gaps"),
                        rs.getInt("skipped"), rs.getInt("parts")})
                .optional().orElse(null);
        return new BookView(book, entry.file(), bookAuthors, hasCover, questions,
                discovery == null ? null : (Instant) discovery[0], discovery == null ? null : (Integer) discovery[1],
                discovery == null ? null : (Integer) discovery[2], discovery == null ? null : (Integer) discovery[3]);
    }

    private static void change(Map<IdentField, Sourced> fields, IdentField field, String value, boolean clearable) {
        if (value == null) {
            return;
        }
        String text = value.strip();
        if (text.isEmpty()) {
            if (!clearable) {
                throw invalid("The " + field.name().toLowerCase() + " cannot be empty");
            }
            fields.put(field, new Sourced(null, null));
        } else {
            fields.put(field,
                    new Sourced(IdentificationRules.checked(field, text, BookService::invalid), FieldSource.USER));
        }
    }

    static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "BOOK_INVALID_METADATA", message);
    }

    private static ApiException notFound(BookId id) {
        return new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No book with id " + id);
    }
}
