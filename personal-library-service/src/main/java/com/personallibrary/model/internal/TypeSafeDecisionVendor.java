package com.personallibrary.model.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.systemone.SystemOneDecisionModel;
import org.springframework.ai.systemone.SystemOneDecisionOptions;
import org.springframework.ai.systemone.api.SystemOneClient;
import org.springframework.ai.systemone.api.SystemOneRetryUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.DecisionProperties;

/**
 * TypeSafe System One (Jev) through Spring AI's {@link SystemOneDecisionModel}, built from the configured key only.
 * Two clients differ in their retry profile and per-attempt timeout (see {@link DecisionProperties}): background
 * (indexing) waits patiently, interactive (a user is waiting) gives up fast. Both honour the vendor's retry hint on
 * 429. Every HTTP exchange is captured for the call log by a buffering interceptor.
 */
final class TypeSafeDecisionVendor extends SpringAiDecisionVendor {

    static final String KEY = "typesafe";

    private final DecisionModel background;
    private final DecisionModel interactive;
    private final Limits limits;

    TypeSafeDecisionVendor(String apiKey, String baseUrl, int maxConcurrency, DecisionProperties properties) {
        super(maxConcurrency, properties);
        this.background = build(apiKey, baseUrl, profile(DecisionPriority.BACKGROUND));
        this.interactive = build(apiKey, baseUrl, profile(DecisionPriority.INTERACTIVE));
        DecisionProperties.Budget b = properties.typesafe();
        this.limits = new Limits(b.maxQuestions(), b.maxRequestTokens(), b.maxQuestionTokens());
    }

    private static DecisionModel build(String apiKey, String baseUrl, DecisionProperties.Profile profile) {
        var policy = SystemOneRetryUtils.honouringRetryAfter(SystemOneRetryUtils.retryPolicy(profile.maxRetries(),
                profile.initialBackoff(), profile.maxBackoff(), profile.totalDeadline()));
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(profile.attemptTimeout()).build());
        factory.setReadTimeout(profile.attemptTimeout());
        RestClient.Builder rest = RestClient.builder().requestFactory(factory).requestInterceptor(CAPTURE);
        SystemOneClient.Builder client = SystemOneClient.builder().apiKey(apiKey).timeout(profile.attemptTimeout())
                .restClientBuilder(rest).retryTemplate(SystemOneRetryUtils.retryTemplate(policy));
        if (baseUrl != null && !baseUrl.isBlank()) {
            client.baseUrl(baseUrl);
        }
        return SystemOneDecisionModel.builder(client.build()).build();
    }

    /** Records status and body of every attempt of the request on this thread; headers are never read. */
    private static final ClientHttpRequestInterceptor CAPTURE = (request, body, execution) -> {
        RawExchange exchange = RawExchange.CURRENT.isBound() ? RawExchange.CURRENT.get() : null;
        RawExchange.Attempt attempt = exchange == null ? null : exchange.begin(body);
        ClientHttpResponse response;
        try {
            response = execution.execute(request, body);
        } catch (IOException e) {
            if (attempt != null) {
                attempt.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            throw e;
        }
        if (attempt == null) {
            return response;
        }
        byte[] bytes;
        try (InputStream in = response.getBody()) {
            bytes = in.readAllBytes();
        }
        attempt.response(response.getStatusCode().value(), bytes);
        return new Buffered(response, bytes);
    };

    /** A response whose body has been read once and can be read again by the client. */
    private record Buffered(ClientHttpResponse delegate, byte[] bytes) implements ClientHttpResponse {

        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return delegate.getStatusCode();
        }

        @Override
        public String getStatusText() throws IOException {
            return delegate.getStatusText();
        }

        @Override
        public HttpHeaders getHeaders() {
            return delegate.getHeaders();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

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
        return LenientDecisionParser.typeSafe(request, body);
    }

    @Override
    protected DecisionOptions options(Request request) {
        return SystemOneDecisionOptions.builder().model(request.model()).build();
    }
}
