package com.personallibrary.catalog;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/**
 * A person who wrote books, identified by the normalised name (case, accents and spacing ignored). Books refer to
 * authors by id ({@link BookAuthor}).
 */
public record Author(
        @Id UUID id,
        @Version Long version,
        String name,
        String normalizedName,
        String sortKey,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static Author create(String name) {
        String display = displayName(name);
        return new Author(UuidV7.generate(), null, display, normalize(display), sortKey(display), null, null);
    }

    /** Collapses whitespace; the stored display name. */
    public static String displayName(String name) {
        return name.strip().replaceAll("\\s+", " ");
    }

    /** Lower case, accents removed, single spaces: the identity of an author. */
    public static String normalize(String name) {
        String decomposed = Normalizer.normalize(displayName(name), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    /** "Eric Evans" sorts as "Evans, Eric"; a single word is its own key. */
    static String sortKey(String display) {
        int space = display.lastIndexOf(' ');
        return space < 0 ? display : display.substring(space + 1) + ", " + display.substring(0, space);
    }
}
