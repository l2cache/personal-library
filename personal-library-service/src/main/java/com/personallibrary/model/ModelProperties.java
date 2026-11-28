package com.personallibrary.model;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration under {@code personal-library.models}.
 *
 * @param roles         deliberate role switch: vendor/model that replaces the one named in every prompt file of the
 *                      role (key: lower-case role name)
 * @param substitutions replacement used only when the requested vendor has no credentials (key: vendor)
 * @param strictVendors fail instead of substituting
 * @param embeddings    default embedding model, used when a call names none
 * @param catalog       selectable models and their capabilities
 */
@ConfigurationProperties("personal-library.models")
public record ModelProperties(
        @DefaultValue Map<String, Choice> roles,
        @DefaultValue Map<String, Choice> substitutions,
        boolean strictVendors,
        @DefaultValue Choice embeddings,
        @DefaultValue Stub stub,
        @DefaultValue List<CatalogEntry> catalog) {

    public record Choice(String vendor, String model) {
    }

    /** @param batchLatency time after which a stub batch reports completion */
    public record Stub(@DefaultValue("0s") Duration batchLatency) {
    }

    public record CatalogEntry(
            String vendor,
            String model,
            List<ModelRole> roles,
            boolean supportsEffort,
            List<Effort> effortLevels,
            boolean supportsTemperature,
            Integer contextWindow,
            boolean structuredOutput,
            boolean tools,
            Integer dimensions,
            boolean vision) {
    }
}
