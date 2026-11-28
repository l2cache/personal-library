package com.personallibrary.model.internal;

import java.time.Duration;

import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.openai.OpenAiDecisionModel;
import org.springframework.ai.openai.OpenAiDecisionOptions;

import com.personallibrary.model.DecisionPriority;

/**
 * The OpenAI Decisions API through Spring AI's {@link OpenAiDecisionModel}, built from the configured key only. The
 * two retry profiles are two models that differ in the client's {@code maxRetries} and request timeout (the OpenAI
 * client backs off exponentially and honours {@code retry-after}).
 */
final class OpenAiDecisionVendor extends SpringAiDecisionVendor {

    static final String KEY = "openai";

    /** OpenAI: at most 400 questions per request; the input is far larger than any state this application sends. */
    private static final Limits LIMITS = new Limits(400, 200_000, 100_000);

    private final DecisionModel background;
    private final DecisionModel interactive;

    OpenAiDecisionVendor(String apiKey, String baseUrl, Duration timeout, int maxConcurrency) {
        super(maxConcurrency);
        // The client's timeout applies to each attempt: 6 attempts of at most a minute stay near the 5 minute budget.
        this.background = build(apiKey, baseUrl, timeout.compareTo(Duration.ofMinutes(1)) > 0
                ? Duration.ofMinutes(1) : timeout, 6);
        this.interactive = build(apiKey, baseUrl, Duration.ofSeconds(10), 2);
    }

    private static DecisionModel build(String apiKey, String baseUrl, Duration timeout, int maxRetries) {
        OpenAiDecisionOptions.Builder options = OpenAiDecisionOptions.builder().apiKey(apiKey).timeout(timeout)
                .maxRetries(maxRetries);
        if (baseUrl != null && !baseUrl.isBlank()) {
            options.baseUrl(baseUrl);
        }
        return OpenAiDecisionModel.builder().options(options.build()).build();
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
        return OpenAiDecisionOptions.builder().model(request.model()).build();
    }
}
