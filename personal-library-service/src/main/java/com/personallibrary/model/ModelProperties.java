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
 * @param batch         batch processing settings
 * @param catalog       selectable models and their capabilities
 */
@ConfigurationProperties("personal-library.models")
public record ModelProperties(
        @DefaultValue Map<String, Choice> roles,
        @DefaultValue Map<String, Choice> substitutions,
        boolean strictVendors,
        @DefaultValue Choice embeddings,
        @DefaultValue Stub stub,
        @DefaultValue Batch batch,
        @DefaultValue List<CatalogEntry> catalog) {

    public record Choice(String vendor, String model) {
    }

    /**
     * @param batchLatency time after which a stub batch can end
     * @param batchPolls   polls a stub batch must have answered "in progress" before it ends
     * @param batchMaxRequests requests one stub batch may hold (a larger set is split)
     */
    public record Stub(@DefaultValue("0s") Duration batchLatency, @DefaultValue("0") int batchPolls,
            @DefaultValue("10000") int batchMaxRequests) {
    }

    /**
     * Batch processing ({@code personal-library.models.batch}).
     *
     * @param pollerEnabled     whether this process polls the vendors (tests that drive the poller turn it off)
     * @param pollInterval      how often the poller looks for batches that are due
     * @param minPoll           first pause between two polls of one batch
     * @param maxPoll           longest pause between two polls (the pause grows by half each time)
     * @param preparedGrace     how long a batch stays {@code PREPARED} before its submit is reconciled with the vendor
     * @param reconcileHorizon  how long after the intent a batch that never shows at the vendor is declared lost
     * @param expiryGrace       time after the vendor's expiry the batch is still polled before it is expired locally
     * @param anthropicVersion  value of the {@code anthropic-version} header
     * @param maxResultMb       most megabytes of a results file read into memory (also capped at an eighth of the heap)
     * @param resultsGiveUp     how long after its expiry a batch the vendor ended may keep failing to deliver readable
     *                          results before it is settled as failed
     */
    public record Batch(@DefaultValue("true") boolean pollerEnabled, @DefaultValue("5s") Duration pollInterval,
            @DefaultValue("30s") Duration minPoll, @DefaultValue("10m") Duration maxPoll,
            @DefaultValue("2m") Duration preparedGrace, @DefaultValue("26h") Duration reconcileHorizon,
            @DefaultValue("1h") Duration expiryGrace, @DefaultValue("2023-06-01") String anthropicVersion,
            @DefaultValue("64") int maxResultMb, @DefaultValue("3d") Duration resultsGiveUp) {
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
