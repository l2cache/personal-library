package com.personallibrary.processing.internal;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Job engine settings.
 *
 * @param workersEnabled whether this process polls for jobs (tests that drive the engine themselves turn it off)
 * @param startupEnqueue whether the application, once started, queues the missing jobs of every catalog-ready book
 *                       ({@link ProcessingStarter}); switch it off for a process that must not touch the existing
 *                       books on startup (a second instance, maintenance, tests that share one database)
 * @param workers        number of worker threads
 * @param pollInterval   pause of an idle worker
 * @param lease          how long a claimed job stays reserved without a heartbeat before another worker may retake it
 * @param maxAttempts    failed executions of one job before it is {@code FAILED} (a crash or a shutdown is not one)
 * @param maxReclaims    takeovers of an expired lease (crashed workers) before a job is {@code FAILED}
 * @param retryBackoff   base of the exponential delay between attempts (base, 2 x base, 4 x base, ...)
 * @param waitingHorizon how long a stage may wait for an outside service ({@code StageWaitingException}) before it fails
 * @param waitingMinDelay first pause of a waiting stage; the pause grows to half the time waited
 * @param waitingMaxDelay longest pause of a waiting stage
 * @param batchMaxRounds  times a stage may submit batches for the same work (a round is one submit); failed or expired
 *                        requests are submitted again until this many rounds were used, then the stage does the rest online
 * @param enrichmentMaxWait how long an enrichment job may wait before the claim treats it as a core job: both its
 *                          {@code run_after} and {@code runnable_since} must be older than this; zero keeps core stages
 *                          ahead of enrichment without limit
 */
@ConfigurationProperties("personal-library.processing")
public record ProcessingProperties(
        @DefaultValue("true") boolean workersEnabled,
        @DefaultValue("true") boolean startupEnqueue,
        @DefaultValue("2") int workers,
        @DefaultValue("1s") Duration pollInterval,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("5") int maxReclaims,
        @DefaultValue("5s") Duration retryBackoff,
        @DefaultValue("12h") Duration waitingHorizon,
        @DefaultValue("30s") Duration waitingMinDelay,
        @DefaultValue("15m") Duration waitingMaxDelay,
        @DefaultValue("3") int batchMaxRounds,
        @DefaultValue("2h") Duration enrichmentMaxWait) {

    public ProcessingProperties {
        if (workers < 1 || maxAttempts < 1 || maxReclaims < 1 || batchMaxRounds < 1) {
            throw new IllegalArgumentException("workers, max-attempts, max-reclaims and batch-max-rounds must be at least 1");
        }
        for (var duration : new Duration[] {pollInterval, lease, retryBackoff, waitingHorizon, waitingMinDelay,
                waitingMaxDelay, enrichmentMaxWait}) {
            if (duration.isNegative()) {
                throw new IllegalArgumentException("processing durations must not be negative: " + duration);
            }
        }
        if (lease.isZero() || pollInterval.isZero()) {
            throw new IllegalArgumentException("lease and poll-interval must be positive");
        }
    }
}
