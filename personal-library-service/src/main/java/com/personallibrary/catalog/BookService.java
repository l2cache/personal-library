package com.personallibrary.catalog;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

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

/** Read access to books (catalog-ready ones are listed) and correction of their metadata. */
@Service
public class BookService {

    public static final int DEFAULT_PAGE_SIZE = 48;
    public static final int MAX_PAGE_SIZE = 200;

    /** A book with the size and SHA-256 of its stored PDF. */
    public record BookWithFile(Book book, BlobInfo file) {
    }

    /** A tag on a book as it is shown. */
    public record BookTagView(UUID id, String name, TagSource source) {
    }

    /** Everything about one book: the aggregate, its file, authors and tags resolved, cover presence. */
    public record BookView(Book book, BlobInfo file, List<Author> authors, List<BookTagView> tags,
            boolean hasCover) {
    }

    /** A line of the catalog grid (the {@code book_card} read model). */
    public record BookCard(UUID id, String title, List<String> authors, String originalFilename, int pageCount,
            IndexingStatus indexingStatus, IdentificationState identificationState, Instant catalogReadyAt,
            boolean hasCover) {
    }

    /** One page of the catalog grid; {@code nextCursor} is null on the last page. */
    public record BookCardPage(List<BookCard> items, String nextCursor) {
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
    private final TagDirectory tags;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    BookService(BookRepository books, PdfBlobStore blobStore, AuthorDirectory authors, TagDirectory tags,
            JdbcClient jdbc, ApplicationEventPublisher events) {
        this.books = books;
        this.blobStore = blobStore;
        this.authors = authors;
        this.tags = tags;
        this.jdbc = jdbc;
        this.events = events;
    }

    /**
     * Catalog-ready books, newest first, one page at a time (keyset pagination on creation time and id).
     *
     * @param cursor {@code nextCursor} of the previous page, null for the first page
     * @param limit  page size, 1 to {@value #MAX_PAGE_SIZE}
     * @throws ApiException {@code CURSOR_INVALID} (400), {@code LIMIT_INVALID} (400)
     */
    public BookCardPage cards(String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        String sql = "SELECT book_id, title, authors, original_filename, page_count, status, identification_state,"
                + " catalog_ready_at, has_cover, created_at FROM book_card ";
        var spec = cursor == null
                ? jdbc.sql(sql + "ORDER BY created_at DESC, book_id DESC LIMIT :limit")
                : position(jdbc.sql(sql + "WHERE (created_at, book_id) < (:created, :id)"
                        + " ORDER BY created_at DESC, book_id DESC LIMIT :limit"), cursor);
        List<BookCard> cards = new ArrayList<>();
        List<String> cursors = new ArrayList<>();
        spec.param("limit", limit + 1).query((rs, row) -> {
            cards.add(new BookCard(rs.getObject("book_id", UUID.class), rs.getString("title"),
                    List.of((String[]) rs.getArray("authors").getArray()), rs.getString("original_filename"),
                    rs.getInt("page_count"), IndexingStatus.valueOf(rs.getString("status")),
                    IdentificationState.valueOf(rs.getString("identification_state")),
                    rs.getObject("catalog_ready_at", OffsetDateTime.class).toInstant(), rs.getBoolean("has_cover")));
            cursors.add(encode(rs.getObject("created_at", OffsetDateTime.class), rs.getObject("book_id", UUID.class)));
            return null;
        }).list();
        if (cards.size() <= limit) {
            return new BookCardPage(List.copyOf(cards), null);
        }
        return new BookCardPage(List.copyOf(cards.subList(0, limit)), cursors.get(limit - 1));
    }

    private static JdbcClient.StatementSpec position(JdbcClient.StatementSpec spec, String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("[|]");
            return spec.param("created", OffsetDateTime.ofInstant(Instant.parse(parts[0]), ZoneOffset.UTC))
                    .param("id", UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
        }
    }

    private static String encode(OffsetDateTime created, UUID id) {
        String position = created.toInstant() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(position.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookWithFile get(BookId id) {
        Book book = books.findById(id.value()).orElseThrow(() -> notFound(id));
        BlobInfo file = blobStore.find(book.pdfBlobId())
                .orElseThrow(() -> new IllegalStateException("Book " + id + " has no stored PDF"));
        return new BookWithFile(book, file);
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
        if (patch.tags() != null) {
            List<String> names = names(patch.tags(), IdentificationRules.TAGS_MAX, IdentificationRules.TAG_MAX,
                    "tags", "A tag");
            Set<BookTag> next = updated.tags().stream().filter(t -> t.source() != TagSource.USER)
                    .collect(Collectors.toCollection(HashSet::new));
            tags.resolve(names, TagSource.USER).forEach(tagId -> next.add(BookTag.byUser(tagId)));
            updated = updated.withTags(next);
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
        Map<UUID, Tag> byId = new HashMap<>();
        tags.find(book.tags().stream().map(BookTag::tagId).toList()).forEach(t -> byId.put(t.id(), t));
        List<BookTagView> tagViews = book.tags().stream()
                .filter(t -> !t.rejectedByUser() && byId.containsKey(t.tagId()))
                .map(t -> new BookTagView(t.tagId(), byId.get(t.tagId()).name(), t.source()))
                .sorted(Comparator.comparing(BookTagView::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(BookTagView::source))
                .toList();
        boolean hasCover = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_image WHERE book_id = :id AND kind = 'COVER')")
                .param("id", book.id()).query(Boolean.class).single();
        return new BookView(book, entry.file(), bookAuthors, tagViews, hasCover);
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
