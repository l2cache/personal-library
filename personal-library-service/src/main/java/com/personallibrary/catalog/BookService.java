package com.personallibrary.catalog;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.PdfBlobStore;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read access to books (catalog-ready ones are listed) and correction of their metadata. */
@Service
public class BookService {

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
            IndexingStatus indexingStatus, Instant catalogReadyAt, boolean hasCover) {
    }

    /** An encoded cover image. */
    public record CoverImage(String contentType, byte[] data) {
    }

    public enum CoverSize {
        COVER, THUMBNAIL
    }

    private final BookRepository books;
    private final PdfBlobStore blobStore;
    private final AuthorDirectory authors;
    private final TagDirectory tags;
    private final JdbcClient jdbc;

    BookService(BookRepository books, PdfBlobStore blobStore, AuthorDirectory authors, TagDirectory tags,
            JdbcClient jdbc) {
        this.books = books;
        this.blobStore = blobStore;
        this.authors = authors;
        this.tags = tags;
        this.jdbc = jdbc;
    }

    /** Catalog-ready books, newest first. */
    public List<BookCard> cards() {
        return jdbc.sql("""
                SELECT id, title, authors, original_filename, page_count, indexing_status, catalog_ready_at,
                       has_cover
                FROM book_card ORDER BY created_at DESC, id DESC""")
                .query((rs, row) -> new BookCard(rs.getObject("id", UUID.class), rs.getString("title"),
                        List.of((String[]) rs.getArray("authors").getArray()), rs.getString("original_filename"),
                        rs.getInt("page_count"), IndexingStatus.valueOf(rs.getString("indexing_status")),
                        rs.getObject("catalog_ready_at", java.time.OffsetDateTime.class).toInstant(),
                        rs.getBoolean("has_cover")))
                .list();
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
     * Corrects metadata; every field that is set becomes {@code USER} provenance.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code BOOK_INVALID_METADATA} (400)
     */
    @Transactional
    public BookView update(BookId id, BookPatch patch) {
        BookWithFile entry = get(id);
        Book book = entry.book();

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
            if (year > 2999) {
                throw invalid("The publication year must be 2999 or earlier");
            }
            fields.put(IdentField.YEAR, year <= 0 ? new Sourced(null, null) : new Sourced(year, FieldSource.USER));
        }
        Book updated = book.withIdentification(Identification.of(fields));

        if (patch.authors() != null) {
            List<String> names = patch.authors().stream().filter(n -> n != null && !n.isBlank()).toList();
            updated = updated.withAuthors(authors.resolve(names), FieldSource.USER);
        }
        if (patch.tags() != null) {
            List<String> names = patch.tags().stream().filter(n -> n != null && !n.isBlank()).toList();
            Set<BookTag> next = updated.tags().stream().filter(t -> t.source() != TagSource.USER)
                    .collect(Collectors.toCollection(java.util.HashSet::new));
            tags.resolve(names, TagSource.USER).forEach(tagId -> next.add(BookTag.byUser(tagId)));
            updated = updated.withTags(next);
        }
        books.save(updated);
        return view(id);
    }

    /** The cover or its thumbnail; empty when the first page could not be rendered. */
    public Optional<CoverImage> cover(BookId id, CoverSize size) {
        if (!books.existsById(id.value())) {
            throw notFound(id);
        }
        return jdbc.sql("SELECT content_type, data FROM book_image WHERE book_id = :id AND kind = :kind")
                .param("id", id.value()).param("kind", size.name())
                .query((rs, row) -> new CoverImage(rs.getString("content_type"), rs.getBytes("data")))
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
        List<BookTagView> tagViews = new ArrayList<>();
        book.tags().stream().filter(t -> !t.rejectedByUser() && byId.containsKey(t.tagId()))
                .map(t -> new BookTagView(t.tagId(), byId.get(t.tagId()).name(), t.source()))
                .sorted(java.util.Comparator.comparing(BookTagView::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(BookTagView::source))
                .forEach(tagViews::add);
        boolean hasCover = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_image WHERE book_id = :id AND kind = 'COVER')")
                .param("id", book.id()).query(Boolean.class).single();
        return new BookView(book, entry.file(), bookAuthors, List.copyOf(tagViews), hasCover);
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
            fields.put(field, new Sourced(Objects.requireNonNull(text), FieldSource.USER));
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "BOOK_INVALID_METADATA", message);
    }

    private static ApiException notFound(BookId id) {
        return new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No book with id " + id);
    }
}
