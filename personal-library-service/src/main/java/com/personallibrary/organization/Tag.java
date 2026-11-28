package com.personallibrary.organization;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/** A flat label; the vocabulary is open. {@code origin} tells who introduced the label. */
public record Tag(
        @Id UUID id,
        @Version Long version,
        String name,
        String normalizedName,
        String description,
        TagSource origin,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static Tag create(String name, TagSource origin) {
        String display = displayName(name);
        return new Tag(UuidV7.generate(), null, display, normalize(display), null, origin, null, null);
    }

    public Tag renamed(String name) {
        String display = displayName(name);
        return new Tag(id, version, display, normalize(display), description, origin, createdAt, updatedAt);
    }

    public Tag withDescription(String description) {
        return new Tag(id, version, name, normalizedName, description, origin, createdAt, updatedAt);
    }

    /** The stored label: control characters removed, whitespace collapsed, Unicode in NFC. */
    public static String displayName(String name) {
        return TextFolding.display(name);
    }

    /**
     * The identity of a tag, the same folding as an author's ({@link TextFolding#key}): NFKC, case and the accents of
     * Latin, Greek and Cyrillic letters ignored, so {@code Café}, {@code CAFE} and {@code cafe} are one tag; marks of
     * other scripts are kept. Symbols stay, so {@code C++}, {@code C#} and {@code .NET} are distinct tags.
     */
    public static String normalize(String name) {
        return TextFolding.key(name);
    }
}
