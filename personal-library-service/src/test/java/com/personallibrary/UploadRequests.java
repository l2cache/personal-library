package com.personallibrary;

import java.nio.charset.StandardCharsets;

import org.springframework.mock.web.MockMultipartFile;

/** Builds the parts of an upload request: the PDF and the optional JSON {@code metadata} part. */
public final class UploadRequests {

    private UploadRequests() {
    }

    public static MockMultipartFile file(String name, byte[] pdf) {
        return new MockMultipartFile("file", name, "application/pdf", pdf);
    }

    /** The {@code metadata} part with the given JSON text. */
    public static MockMultipartFile metadata(String json) {
        return new MockMultipartFile("metadata", "metadata", "application/json",
                json.getBytes(StandardCharsets.UTF_8));
    }
}
