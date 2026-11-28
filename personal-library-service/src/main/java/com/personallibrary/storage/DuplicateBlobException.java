package com.personallibrary.storage;

import java.util.UUID;

/**
 * A blob with the same SHA-256 is already stored. {@code existingId} is known when the duplicate was seen before the
 * insert; when a concurrent upload won the race it is {@code null} and {@link PdfBlobStore#findBySha256} finds it
 * after the failed transaction has been rolled back.
 */
public class DuplicateBlobException extends RuntimeException {

    private final String sha256;
    private final UUID existingId;

    public DuplicateBlobException(String sha256, UUID existingId) {
        super("A PDF with identical content is already stored: " + sha256);
        this.sha256 = sha256;
        this.existingId = existingId;
    }

    public String sha256() {
        return sha256;
    }

    public UUID existingId() {
        return existingId;
    }
}
