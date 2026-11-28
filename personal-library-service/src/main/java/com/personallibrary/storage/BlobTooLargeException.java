package com.personallibrary.storage;

/** The stream being stored exceeded the byte limit. */
public class BlobTooLargeException extends RuntimeException {

    private final long limit;

    public BlobTooLargeException(long limit) {
        super("Content exceeds " + limit + " bytes");
        this.limit = limit;
    }

    public long limit() {
        return limit;
    }
}
