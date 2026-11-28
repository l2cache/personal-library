package com.personallibrary.catalog;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Embedded;
import org.springframework.data.relational.core.mapping.MappedCollection;

/**
 * A book on the shelf: its stored PDF ({@code pdfBlobId} refers to the storage module), identification with
 * provenance, authors and tags (by id), the indexing plan and readiness. Aggregate root persisted by Spring Data JDBC;
 * see {@code shared/JdbcConfiguration} for the id and version conventions.
 *
 * <p>Readiness: a book is stored first ({@code identificationStatus.state = PENDING}, {@code catalogReadyAt} null,
 * not listed) and becomes catalog-ready when identification finished one way or the other: identified by the model,
 * supplied by the owner, or {@code FALLBACK} (the model failed; the entry carries the best local identification).
 * The database enforces that {@code catalogReadyAt} is null exactly while the state is {@code PENDING}. The cover
 * images are not part of the aggregate; they live in {@code book_image}.
 *
 * @param authorsSource provenance of the author list, null when the book has no authors
 * @param tocPages      page ranges of the table of contents supplied by the owner ({@link PageRange#format})
 */
public record Book(
        @Id UUID id,
        @Version Long version,
        UUID pdfBlobId,
        String originalFilename,
        int pageCount,
        @ReadOnlyProperty IndexingStatus indexingStatus,
        @Embedded.Nullable Identification identification,
        FieldSource authorsSource,
        @MappedCollection(idColumn = "book_id", keyColumn = "ordinal") List<BookAuthor> authors,
        @MappedCollection(idColumn = "book_id") Set<BookTag> tags,
        IndexingMode indexingMode,
        @Column("toc_page_ranges") String tocPages,
        @Embedded.Nullable(prefix = "identification_") IdentificationStatus identificationStatus,
        Instant catalogReadyAt,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    /** A new, not yet persisted book that is stored but not yet catalog-ready. */
    public static Book create(UUID id, UUID pdfBlobId, String originalFilename, int pageCount,
            Identification identification, FieldSource authorsSource, List<UUID> authorIds, Set<BookTag> tags,
            IndexingMode indexingMode, String tocPages) {
        return new Book(id, null, pdfBlobId, originalFilename, pageCount, IndexingStatus.PENDING, identification,
                authorsSource, authorIds.stream().map(BookAuthor::new).toList(), Set.copyOf(tags), indexingMode,
                tocPages, IdentificationStatus.PENDING, null, null, null);
    }

    public static UUID newId() {
        return UuidV7.generate();
    }

    public BookId bookId() {
        return new BookId(id);
    }

    public boolean catalogReady() {
        return catalogReadyAt != null;
    }

    public Book withIdentification(Identification identification) {
        return new Book(id, version, pdfBlobId, originalFilename, pageCount, indexingStatus, identification,
                authorsSource, authors, tags, indexingMode, tocPages, identificationStatus, catalogReadyAt,
                createdAt, updatedAt);
    }

    /** The author list; {@code source} is dropped (null) for an empty list so that "no authors" has no provenance. */
    public Book withAuthors(List<UUID> authorIds, FieldSource source) {
        return new Book(id, version, pdfBlobId, originalFilename, pageCount, indexingStatus, identification,
                authorIds.isEmpty() ? null : source, authorIds.stream().map(BookAuthor::new).toList(), tags,
                indexingMode, tocPages, identificationStatus, catalogReadyAt, createdAt, updatedAt);
    }

    public Book withTags(Set<BookTag> tags) {
        return new Book(id, version, pdfBlobId, originalFilename, pageCount, indexingStatus, identification,
                authorsSource, authors, Set.copyOf(tags), indexingMode, tocPages, identificationStatus,
                catalogReadyAt, createdAt, updatedAt);
    }

    /** The identification step finished with {@code status}; the book is catalog-ready from {@code readyAt} on. */
    public Book identified(IdentificationStatus status, Instant readyAt) {
        return new Book(id, version, pdfBlobId, originalFilename, pageCount, indexingStatus, identification,
                authorsSource, authors, tags, indexingMode, tocPages, status,
                catalogReadyAt != null ? catalogReadyAt : readyAt, createdAt, updatedAt);
    }
}
