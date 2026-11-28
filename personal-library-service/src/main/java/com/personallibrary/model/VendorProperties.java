package com.personallibrary.model;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Connection settings per vendor ({@code personal-library.vendors.<vendor>}). A blank API key means the vendor has no
 * credentials and no client is built for it.
 */
@ConfigurationProperties("personal-library.vendors")
public record VendorProperties(@DefaultValue Vendor anthropic, @DefaultValue Vendor openai) {

    /**
     * @param baseUrl overrides the vendor's default endpoint (used by tests against a local server)
     */
    public record Vendor(String apiKey, String baseUrl, @DefaultValue("120s") Duration timeout,
            @DefaultValue("2") int maxRetries) {

        public boolean hasKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
