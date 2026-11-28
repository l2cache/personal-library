package com.personallibrary.organization;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.http.HttpStatus;

/**
 * A named collection of books. A {@link CollectionKind#MANUAL} collection keeps its books in {@code collection_book}
 * (see {@link CollectionService}); a {@link CollectionKind#SMART} one holds {@link CatalogCriteria} and no books: its
 * membership is whatever those criteria match when it is read, so it follows the library by construction. The kind
 * never changes. Names are unique by their folded form ({@link TextFolding#key}), like tags.
 */
@Table("collection")
public record BookCollection(
        @Id UUID id,
        @Version Long version,
        CollectionKind kind,
        String name,
        String normalizedName,
        String description,
        @Column("criteria") StoredCriteria storedCriteria,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static final int NAME_MAX = 100;
    public static final int DESCRIPTION_MAX = 500;

    public static BookCollection manual(String name, String description) {
        String display = checkedName(name);
        return new BookCollection(UuidV7.generate(), null, CollectionKind.MANUAL, display, TextFolding.key(display),
                checkedDescription(description), null, null, null);
    }

    /** @throws ApiException {@code COLLECTION_INVALID} (400) when the criteria filter nothing */
    public static BookCollection smart(String name, String description, CatalogCriteria criteria) {
        String display = checkedName(name);
        return new BookCollection(UuidV7.generate(), null, CollectionKind.SMART, display, TextFolding.key(display),
                checkedDescription(description), StoredCriteria.of(checkedCriteria(criteria)), null, null);
    }

    /** The readable criteria of a smart collection; null for a manual one and for unreadable stored criteria. */
    public CatalogCriteria criteria() {
        return storedCriteria == null ? null : storedCriteria.criteria();
    }

    public BookCollection renamed(String newName) {
        String display = checkedName(newName);
        return new BookCollection(id, version, kind, display, TextFolding.key(display), description, storedCriteria,
                createdAt, updatedAt);
    }

    /** An empty description clears it. */
    public BookCollection described(String newDescription) {
        return new BookCollection(id, version, kind, name, normalizedName, checkedDescription(newDescription),
                storedCriteria, createdAt, updatedAt);
    }

    /** @throws ApiException {@code COLLECTION_NOT_SMART} (409) for a manual collection */
    public BookCollection withCriteria(CatalogCriteria newCriteria) {
        if (kind != CollectionKind.SMART) {
            throw new ApiException(HttpStatus.CONFLICT, "COLLECTION_NOT_SMART",
                    "Only a smart collection has criteria");
        }
        return new BookCollection(id, version, kind, name, normalizedName, description,
                StoredCriteria.of(checkedCriteria(newCriteria)), createdAt, updatedAt);
    }

    private static CatalogCriteria checkedCriteria(CatalogCriteria criteria) {
        if (criteria == null || criteria.isEmpty()) {
            throw invalid("A smart collection needs at least one criterion; without any it would hold every book");
        }
        return criteria;
    }

    private static String checkedName(String name) {
        String display = TextFolding.display(name);
        if (display.isEmpty()) {
            throw invalid("A collection needs a name");
        }
        if (display.length() > NAME_MAX) {
            throw invalid("A collection name has at most " + NAME_MAX + " characters");
        }
        return display;
    }

    private static String checkedDescription(String description) {
        String display = description == null ? "" : TextFolding.display(description);
        if (display.length() > DESCRIPTION_MAX) {
            throw invalid("A description has at most " + DESCRIPTION_MAX + " characters");
        }
        return display.isEmpty() ? null : display;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "COLLECTION_INVALID", message);
    }
}
