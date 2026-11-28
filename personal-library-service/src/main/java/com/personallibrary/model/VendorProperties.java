package com.personallibrary.model;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Connection settings per vendor ({@code personal-library.vendors.<vendor>}). A blank API key means the vendor has no
 * credentials and no client is built for it.
 */
@ConfigurationProperties("personal-library.vendors")
public record VendorProperties(@DefaultValue Vendor anthropic, @DefaultValue Vendor openai,
        @DefaultValue Vendor typesafe, @DefaultValue Vendor voyage) {

    /**
     * @param baseUrl        overrides the vendor's default endpoint (used by tests against a local server)
     * @param maxConcurrency requests of one vendor in flight at the same time (decisions); keeps background workers
     *                       under the vendor's rate limits
     * @param tokensPerMinute  when above 0, an embedding vendor adapter spaces its requests so that no more than this
     *                       many (estimated) input tokens go out in any minute; 0 sends as fast as the vendor accepts
     */
    public record Vendor(String apiKey, String baseUrl, @DefaultValue("120s") Duration timeout,
            @DefaultValue("2") int maxRetries, @DefaultValue("4") int maxConcurrency,
            @DefaultValue("0") int tokensPerMinute) {

        public boolean hasKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
