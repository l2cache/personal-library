package com.personallibrary.storage;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the disposable local cache.
 *
 * @param directory root of the cache; created on demand
 * @param maxBytes  size budget for materialised PDFs; least recently used copies are evicted beyond it
 */
@ConfigurationProperties("personal-library.cache")
public record CacheProperties(
        Path directory,
        @DefaultValue("10737418240") long maxBytes) {
}
