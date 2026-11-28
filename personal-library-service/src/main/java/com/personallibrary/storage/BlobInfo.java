package com.personallibrary.storage;

import java.util.UUID;

/** Stored PDF: identity, byte size and lowercase hex SHA-256 of its content. */
public record BlobInfo(UUID id, long sizeBytes, String sha256) {
}
