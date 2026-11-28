package com.personallibrary.shared;

import java.util.UUID;

/**
 * Identifier of a book. Identifiers are UUIDv7 so that they sort by creation time.
 */
public record BookId(UUID value) {

    public BookId {
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
    }

    public static BookId newId() {
        return new BookId(UuidV7.generate());
    }

    public static BookId of(String text) {
        return new BookId(UUID.fromString(text));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}