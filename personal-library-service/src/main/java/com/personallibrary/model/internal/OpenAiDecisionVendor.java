package com.personallibrary.model.internal;

import java.io.IOException;

import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.openai.OpenAiDecisionModel;
import org.springframework.ai.openai.OpenAiDecisionOptions;

import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.DecisionProperties;

import okhttp3.Interceptor;
import okhttp3.ResponseBody;

/**
 * The OpenAI Decisions API through Spring AI's {@link OpenAiDecisionModel}, built from the configured key only. The
 * two retry profiles are two models that differ in the client's {@code maxRetries} and request timeout (the OpenAI
 * client backs off exponentially and honours {@code retry-after}); the hard total deadline is enforced by the base
 * class. Every HTTP exchange is captured for the call log by an OkHttp interceptor.
 */
final class OpenAiDecisionVendor extends SpringAiDecisionVendor {

    static final String KEY = "openai";

    private final DecisionModel background;
    private final DecisionModel interactive;
    private final Limits limits;

    OpenAiDecisionVendor(String apiKey, String baseUrl, int maxConcurrency, DecisionProperties properties) {
        super(maxConcurrency, properties);
        this.background = build(apiKey, baseUrl, profile(DecisionPriority.BACKGROUND));
        this.interactive = build(apiKey, baseUrl, profile(DecisionPriority.INTERACTIVE));
        DecisionProperties.Budget b = properties.openai();
        this.limits = new Limits(b.maxQuestions(), b.maxRequestTokens(), b.maxQuestionTokens());
    }

    private static DecisionModel build(String apiKey, String baseUrl, DecisionProperties.Profile profile) {
        OpenAiDecisionOptions.Builder options = OpenAiDecisionOptions.builder().apiKey(apiKey)
                .timeout(profile.attemptTimeout()).maxRetries(profile.maxRetries());
        if (baseUrl != null && !baseUrl.isBlank()) {
            options.baseUrl(baseUrl);
        }
        return OpenAiDecisionModel.builder().options(options.build())
                .httpClientBuilderCustomizer(http -> http.interceptor(CAPTURE)).build();
    }

    /** Records status and body of every attempt of the request on this thread; headers are never read. */
    private static final Interceptor CAPTURE = chain -> {
        RawExchange exchange = RawExchange.CURRENT.isBound() ? RawExchange.CURRENT.get() : null;
        okhttp3.Response response;
        try {
            response = chain.proceed(chain.request());
        } catch (IOException e) {
            if (exchange != null) {
                exchange.recordFailure(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            throw e;
        }
        if (exchange == null || response.body() == null) {
            return response;
        }
        byte[] bytes = response.body().bytes();
        exchange.record(response.code(), bytes);
        return response.newBuilder().body(ResponseBody.create(response.body().contentType(), bytes)).build();
    };

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Limits limits() {
        return limits;
    }

    @Override
    protected DecisionModel model(DecisionPriority priority) {
        return priority == DecisionPriority.INTERACTIVE ? interactive : background;
    }

    @Override
    protected Response parseLenient(Request request, tools.jackson.databind.JsonNode body) {
        return LenientDecisionParser.openAi(request, body);
    }

    @Override
    protected DecisionOptions options(Request request) {
        return OpenAiDecisionOptions.builder().model(request.model()).build();
    }
}
