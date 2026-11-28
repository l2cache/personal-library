package com.personallibrary.catalog;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Upload eligibility limits. Both are inclusive: a file of exactly {@code maxBytes} bytes or {@code maxPages} pages
 * is accepted.
 *
 * @param maxBytes largest accepted file in bytes (200 MiB)
 * @param maxPages largest accepted page count
 */
@ConfigurationProperties("personal-library.upload")
public record UploadProperties(
        @DefaultValue("209715200") long maxBytes,
        @DefaultValue("2000") int maxPages) {
}
