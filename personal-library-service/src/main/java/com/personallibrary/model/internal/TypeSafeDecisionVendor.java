package com.personallibrary.model.internal;

import java.time.Duration;

import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.systemone.SystemOneDecisionModel;
import org.springframework.ai.systemone.SystemOneDecisionOptions;
import org.springframework.ai.systemone.api.SystemOneClient;
import org.springframework.ai.systemone.api.SystemOneRetryUtils;

import com.personallibrary.model.DecisionPriority;

/**
 * TypeSafe System One (Jev) through Spring AI's {@link SystemOneDecisionModel}, built from the configured key only.
 * Two clients differ in their retry profile: background (indexing) waits patiently, interactive (a user is waiting)
 * gives up fast. Both honour the vendor's retry hint on 429 and 529.
 */
final class TypeSafeDecisionVendor extends SpringAiDecisionVendor {

    static final String KEY = "typesafe";

    /** TypeSafe: 64k tokens per request, 32k per question; no documented limit on the number of questions. */
    private static final Limits LIMITS = new Limits(1_000, 64_000, 32_000);

    private final DecisionModel background;
    private final DecisionModel interactive;

    TypeSafeDecisionVendor(String apiKey, String baseUrl, Duration timeout, int maxConcurrency) {
        super(maxConcurrency);
        this.background = build(apiKey, baseUrl, timeout, SystemOneRetryUtils.honouringRetryAfter(
                SystemOneRetryUtils.retryPolicy(6, Duration.ofSeconds(1), Duration.ofSeconds(60),
                        Duration.ofMinutes(5))));
        this.interactive = build(apiKey, baseUrl, timeout, SystemOneRetryUtils.honouringRetryAfter(
                SystemOneRetryUtils.retryPolicy(2, Duration.ofSeconds(1), Duration.ofSeconds(4),
                        Duration.ofSeconds(10))));
    }

    private static DecisionModel build(String apiKey, String baseUrl, Duration timeout,
            org.springframework.core.retry.RetryPolicy policy) {
        SystemOneClient.Builder client = SystemOneClient.builder().apiKey(apiKey).timeout(timeout)
                .retryTemplate(SystemOneRetryUtils.retryTemplate(policy));
        if (baseUrl != null && !baseUrl.isBlank()) {
            client.baseUrl(baseUrl);
        }
        return SystemOneDecisionModel.builder(client.build()).build();
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Limits limits() {
        return LIMITS;
    }

    @Override
    protected DecisionModel model(DecisionPriority priority) {
        return priority == DecisionPriority.INTERACTIVE ? interactive : background;
    }

    @Override
    protected DecisionOptions options(Request request) {
        return SystemOneDecisionOptions.builder().model(request.model()).build();
    }
}
