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
        String decomposed = Normalizer.normalize(displayName(name), Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(decomposed.length());
        boolean foldMarks = false;
        for (int i = 0; i < decomposed.length(); ) {
            int cp = decomposed.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            boolean mark = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
            if (mark) {
                if (!foldMarks) {
                    out.appendCodePoint(cp);
                }
                continue;
            }
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            foldMarks = script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.GREEK
                    || script == Character.UnicodeScript.CYRILLIC;
            out.appendCodePoint(cp == '.' ? ' ' : cp);
        }
        String composed = Normalizer.normalize(out.toString(), Normalizer.Form.NFC);
        return composed.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    /** "Eric Evans" sorts as "Evans, Eric"; a single word is its own key. */
    static String sortName(String display) {
        int space = display.lastIndexOf(' ');
        return space < 0 ? display : display.substring(space + 1) + ", " + display.substring(0, space);
    }
}
