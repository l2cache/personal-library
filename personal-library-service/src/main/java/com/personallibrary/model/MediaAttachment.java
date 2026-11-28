package com.personallibrary.model;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/**
 * An image (or other media) that travels with a generation request. The call log does not keep the bytes: it records
 * {@link #describe()} (media type, size, SHA-256 and {@code source}).
 *
 * @param mediaType for example {@code image/png}
 * @param source    where the bytes come from, for example {@code book:<id>/COVER}; stored in the call log
 */
public record MediaAttachment(String mediaType, byte[] data, String source) {

    public int size() {
        return data.length;
    }

    public String sha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the call log stores instead of the bytes. */
    public Map<String, Object> describe() {
        return Map.of("mediaType", mediaType, "bytes", size(), "sha256", sha256(), "source", source);
    }
}
