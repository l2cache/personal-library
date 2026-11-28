package com.personallibrary.organization;

import java.time.Instant;
import java.util.UUID;

import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;

/**
 * A subject: a category ({@code parentId} null) or a subcategory of one. The two-level rule is checked by
 * {@link CategoryTree} and, as a last line, by a database trigger.
 */
public record Category(
        @Id UUID id,
        @Version Long version,
        UUID parentId,
        String name,
        int ordinal,
        @CreatedDate Instant createdAt,
        @LastModifiedDate Instant updatedAt) {

    public static Category create(UUID parentId, String name, int ordinal) {
        return new Category(UuidV7.generate(), null, parentId, displayName(name), ordinal, null, null);
    }

    public Category renamed(String name) {
        return new Category(id, version, parentId, displayName(name), ordinal, createdAt, updatedAt);
    }

    public Category movedTo(UUID parentId) {
        return new Category(id, version, parentId, name, ordinal, createdAt, updatedAt);
    }

    public Category withOrdinal(int ordinal) {
        return new Category(id, version, parentId, name, ordinal, createdAt, updatedAt);
    }

    public static String displayName(String name) {
        return TextFolding.display(name);
    }
}
