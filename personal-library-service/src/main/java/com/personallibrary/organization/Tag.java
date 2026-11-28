package com.personallibrary.organization;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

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

    public static String displayName(String name) {
        return name.strip().replaceAll("\\s+", " ");
    }

    public static String normalize(String name) {
        return displayName(name).toLowerCase(Locale.ROOT);
    }
}
