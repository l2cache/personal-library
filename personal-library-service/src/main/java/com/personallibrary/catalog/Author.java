package com.personallibrary.catalog;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/**
 * A person who wrote books, identified by the normalised name (see {@link #normalize}). Books refer to authors by id
 * ({@link BookAuthor}).
 */
public record Author(
        @Id UUID id,
        @Version Long version,
        String displayName,
        String sortName,
        String normalizedName,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static Author create(String name) {
        String display = displayName(name);
        return new Author(UuidV7.generate(), null, display, sortName(display), normalize(display), null, null);
    }

    /** Collapses whitespace; the stored display name. */
    public static String displayName(String name) {
        return name.strip().replaceAll("\\s+", " ");
    }

    /**
     * The identity of an author: lower case, spacing and periods ignored ("J.R.R. Tolkien" equals "J. R. R. Tolkien"),
     * and accents removed only from Latin, Greek and Cyrillic letters. In other scripts (Devanagari, Arabic, Hebrew,
     * Thai, ...) combining marks carry meaning and are kept.
     */
    public static String normalize(String name) {
        return TextFolding.fold(displayName(name).replace('.', ' '));
    }

    /** "Eric Evans" sorts as "Evans, Eric"; a single word is its own key. */
    static String sortName(String display) {
        int space = display.lastIndexOf(' ');
        return space < 0 ? display : display.substring(space + 1) + ", " + display.substring(0, space);
    }
}
