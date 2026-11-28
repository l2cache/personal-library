package com.personallibrary.storage;

import java.util.UUID;

/** A blob with the same SHA-256 is already stored. */
public class DuplicateBlobException extends RuntimeException {

    private final UUID existingId;

    public DuplicateBlobException(UUID existingId) {
        super("A PDF with identical content is already stored: " + existingId);
        this.existingId = existingId;
    }

    public UUID existingId() {
        return existingId;
    }
}
