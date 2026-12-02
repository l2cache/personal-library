package com.personallibrary.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.RerankGateway;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.RetrievalSettings;

/** The reranker stage on its own: ordering, bounds, and what happens when the model cannot be asked. */
class PassageRerankerTest {

    /** Records the calls and answers with {@code scorer}; {@code resolveFails} makes the vendor unavailable. */
    static class FakeGateway implements RerankGateway {
        final List<Call> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        Function<Call, double[]> scorer = call -> new double[call.documents().size()];
        ModelException resolveFails;
        RuntimeException callFails;
        Limits limits = new Limits(1000, 600_000);

        @Override
        public ResolvedModel resolve(String vendor, String model) {
            if (resolveFails != null) {
                throw resolveFails;
            }
            return new ResolvedModel(vendor, model, vendor, model, "test", null);
        }

        @Override
        public Limits limits(String vendor, String model) {
            return limits;
        }

        @Override
        public Result rerank(Call call) {
            calls.add(call);
            if (callFails != null) {
                throw callFails;
            }
            return new Result(UUID.randomUUID(), scorer.apply(call), TokenUsage.of(10, 0),
                    resolve(call.vendor(), call.model()), 5);
        }
    }

    private static RerankProperties properties(Boolean enabled, int candidates, int maxChars) {
        return new RerankProperties(enabled, "voyage", "rerank-2.5", candidates, maxChars, Duration.ofSeconds(7),
                Duration.ofSeconds(30));
    }

    private static Passage passage(String text, double fusedScore) {
        return new Passage(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Kind.CHAPTER, "Chapter", "Chapter",
                text, 0, 0, text.length(), 1, 1, null, null, 0, fusedScore, 1, null, 1);
    }

    private static List<Passage> pool(int n) {
        List<Passage> pool = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            pool.add(passage("passage " + i, 1.0 / (i + 1)));
        }
        return pool;
    }

    private static final CallContext CONTEXT = CallContext.of("SEARCH");

    private static PassageReranker.Outcome run(FakeGateway gateway, RerankProperties properties, List<Passage> pool,
            RetrievalSettings settings) {
        return new PassageReranker(gateway, properties).rerank("a question", pool, settings, CONTEXT);
    }

    @Test
    void passagesAreOrderedByTheRerankScoreWhichReplacesTheFusedScore() {
        FakeGateway gateway = new FakeGateway();
        gateway.scorer = call -> new double[] {0.1, 0.9, 0.5, 0.7};
        List<Passage> pool = pool(4);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());

        assertThat(outcome.pool()).extracting(Passage::chunkId).containsExactly(pool.get(1).chunkId(),
                pool.get(3).chunkId(), pool.get(2).chunkId(), pool.get(0).chunkId());
        assertThat(outcome.pool()).extracting(Passage::score).containsExactly(0.9, 0.7, 0.5, 0.1);
        assertThat(outcome.report().applied()).isTrue();
        assertThat(outcome.report().candidates()).isEqualTo(4);
        assertThat(outcome.report().callId()).isNotNull();
    }

    @Test
    void equalScoresKeepTheFusedOrder() {
        FakeGateway gateway = new FakeGateway();
        gateway.scorer = call -> new double[] {0.5, 0.5, 0.5};
        List<Passage> pool = pool(3);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());

        assertThat(outcome.pool()).extracting(Passage::chunkId).containsExactlyElementsOf(
                pool.stream().map(Passage::chunkId).toList());
    }

    @Test
    void onlyTheCandidatesAreRerankedAndTheRestFollowsInTheFusedOrder() {
        FakeGateway gateway = new FakeGateway();
        gateway.scorer = call -> new double[] {0.1, 0.9, 0.5};
        List<Passage> pool = pool(5);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 3, 4000), pool, RetrievalSettings.defaults());

        assertThat(gateway.calls.get(0).documents()).containsExactly("passage 0", "passage 1", "passage 2");
        assertThat(outcome.pool()).extracting(Passage::chunkId).containsExactly(pool.get(1).chunkId(),
                pool.get(2).chunkId(), pool.get(0).chunkId(), pool.get(3).chunkId(), pool.get(4).chunkId());
        assertThat(outcome.report().candidates()).isEqualTo(3);
    }

    @Test
    void theCallIsLoggedUnderTheSearchRerankPurposeWithTheTimeoutAndTheTrace() {
        FakeGateway gateway = new FakeGateway();
        UUID trace = UUID.randomUUID();

        List<Passage> pool = pool(3);
        new PassageReranker(gateway, properties(null, 60, 4000)).rerank("a question", pool,
                RetrievalSettings.defaults(), new CallContext(trace, "SEARCH", null, null, null, null));

        RerankGateway.Call call = gateway.calls.get(0);
        assertThat(call.context().purpose()).isEqualTo("SEARCH_RERANK");
        assertThat(call.context().traceId()).isEqualTo(trace);
        assertThat(call.timeout()).isEqualTo(Duration.ofSeconds(7));
        assertThat(call.query()).isEqualTo("a question");
        assertThat(call.references()).containsExactlyElementsOf(pool.stream().map(p -> p.chunkId().toString()).toList());
    }

    // ----- truncation and limits

    @Test
    void aLongPassageIsCutAndCounted() {
        FakeGateway gateway = new FakeGateway();
        List<Passage> pool = List.of(passage("x".repeat(500), 1), passage("short", 0.5));

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 300), pool, RetrievalSettings.defaults());

        assertThat(gateway.calls.get(0).documents().get(0)).hasSize(300);
        assertThat(gateway.calls.get(0).documents().get(1)).isEqualTo("short");
        assertThat(outcome.report().truncated()).isEqualTo(1);
        assertThat(outcome.pool().get(0).text()).hasSize(500); // the passage itself is not changed
    }

    @Test
    void aCutNeverSplitsASurrogatePair() {
        String text = "a".repeat(299) + "😀" + "tail"; // the emoji straddles the limit of 300 units

        assertThat(PassageReranker.cut(text, 300)).hasSize(299);
        assertThat(PassageReranker.cut("a".repeat(400), 300)).hasSize(300);
    }

    @Test
    void noMoreDocumentsThanTheVendorTakes() {
        FakeGateway gateway = new FakeGateway();
        gateway.limits = new RerankGateway.Limits(4, 600_000);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool(10), RetrievalSettings.defaults());

        assertThat(gateway.calls.get(0).documents()).hasSize(4);
        assertThat(outcome.pool()).hasSize(10);
        assertThat(outcome.report().candidates()).isEqualTo(4);
    }

    @Test
    void noMoreTokensThanTheVendorTakes() {
        FakeGateway gateway = new FakeGateway();
        // each passage is 3,000 characters plus the 10-character query, and a character is at most a token
        gateway.limits = new RerankGateway.Limits(1000, 7_000);
        List<Passage> pool = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            pool.add(passage("y".repeat(3000), 1.0 / (i + 1)));
        }

        PassageReranker.Outcome outcome = new PassageReranker(gateway, properties(null, 60, 4000)).rerank("0123456789",
                pool, RetrievalSettings.defaults(), CONTEXT);

        assertThat(gateway.calls.get(0).documents()).hasSize(2);
        assertThat(outcome.report().candidates()).isEqualTo(2);
        assertThat(outcome.report().applied()).isTrue();
    }

    @Test
    void aPoolOfOneIsNotSentAnywhere() {
        FakeGateway gateway = new FakeGateway();

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool(1), RetrievalSettings.defaults());

        assertThat(gateway.calls).isEmpty();
        assertThat(outcome.report().applied()).isTrue();
    }

    // ----- failures

    @Test
    void aFailedCallKeepsTheFusedOrderAndSaysWhy() {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED", "Voyage answered HTTP 500");
        List<Passage> pool = pool(4);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());

        assertThat(outcome.pool()).isSameAs(pool);
        assertThat(outcome.report().requested()).isTrue();
        assertThat(outcome.report().applied()).isFalse();
        assertThat(outcome.report().reason()).contains("MODEL_CALL_FAILED").contains("HTTP 500");
        assertThat(outcome.report().callId()).isNull();
    }

    @Test
    void aTimeoutKeepsTheFusedOrderAndSaysSo() {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = new ModelException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_CALL_TIMEOUT",
                "Voyage did not answer within the time allowed");
        List<Passage> pool = pool(4);

        PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());

        assertThat(outcome.pool()).isSameAs(pool);
        assertThat(outcome.report().applied()).isFalse();
        assertThat(outcome.report().reason()).contains("MODEL_CALL_TIMEOUT");
    }

    @Test
    void anUnexpectedExceptionAndAnUnusableAnswerAreFailuresToo() {
        FakeGateway crashing = new FakeGateway();
        crashing.callFails = new IllegalStateException("boom");
        FakeGateway short_ = new FakeGateway();
        short_.scorer = call -> new double[] {0.1};
        FakeGateway nan = new FakeGateway();
        nan.scorer = call -> new double[] {0.1, Double.NaN, 0.3};

        for (FakeGateway gateway : List.of(crashing, short_, nan)) {
            List<Passage> pool = pool(3);
            PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());
            assertThat(outcome.pool()).isSameAs(pool);
            assertThat(outcome.report().applied()).isFalse();
            assertThat(outcome.report().reason()).isNotBlank();
        }
    }

    @Test
    void withoutAKeyTheDefaultIsOffQuietlyButAnExplicitRequestIsReported() {
        FakeGateway gateway = new FakeGateway();
        gateway.resolveFails = ModelException.unavailable("Vendor voyage has no API key");
        List<Passage> pool = pool(3);

        PassageReranker.Outcome byDefault = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());
        PassageReranker.Outcome configured = run(gateway, properties(true, 60, 4000), pool,
                RetrievalSettings.defaults());
        PassageReranker.Outcome perSearch = run(gateway, properties(null, 60, 4000), pool,
                new RetrievalPatchHelper().withRerank(true));

        assertThat(byDefault.report().requested()).isFalse();
        assertThat(configured.report().requested()).isTrue();
        assertThat(configured.report().applied()).isFalse();
        assertThat(configured.report().reason()).contains("MODEL_VENDOR_UNAVAILABLE").contains("no API key");
        assertThat(perSearch.report().applied()).isFalse();
        assertThat(perSearch.report().reason()).contains("no API key");
        assertThat(gateway.calls).isEmpty();
        assertThat(byDefault.pool()).isSameAs(pool);
    }

    @Test
    void anythingThatGoesWrongBeforeTheCallIsAFallbackToo() {
        List<Passage> pool = pool(3);
        FakeGateway resolving = new FakeGateway() {
            @Override
            public ResolvedModel resolve(String vendor, String model) {
                throw new IllegalStateException("registry broken");
            }
        };
        FakeGateway limiting = new FakeGateway() {
            @Override
            public Limits limits(String vendor, String model) {
                throw new NullPointerException("no limits");
            }
        };

        for (FakeGateway gateway : List.of(resolving, limiting)) {
            PassageReranker.Outcome outcome = run(gateway, properties(null, 60, 4000), pool, RetrievalSettings.defaults());
            assertThat(outcome.pool()).isSameAs(pool);
            assertThat(outcome.report().requested()).isTrue();
            assertThat(outcome.report().applied()).isFalse();
            assertThat(outcome.report().reason()).containsAnyOf("IllegalStateException", "NullPointerException");
            assertThat(gateway.calls).isEmpty();
        }
    }

    // ----- the circuit breaker

    /** A clock the test moves. */
    private static final class Clock implements java.util.function.LongSupplier {
        long nanos = 1_000_000_000L;

        @Override
        public long getAsLong() {
            return nanos;
        }

        void advance(Duration d) {
            nanos += d.toNanos();
        }
    }

    private static ModelException failure(String code) {
        return new ModelException(HttpStatus.BAD_GATEWAY, code, "Voyage is down");
    }

    @Test
    void aTimeoutOpensTheBreakerAndTheNextSearchesSkipTheCallUntilTheWindowEnds() {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = failure("MODEL_CALL_TIMEOUT");
        Clock clock = new Clock();
        PassageReranker reranker = new PassageReranker(gateway, properties(null, 60, 4000), clock);
        List<Passage> pool = pool(4);

        PassageReranker.Outcome first = reranker.rerank("q", pool, RetrievalSettings.defaults(), CONTEXT);
        assertThat(gateway.calls).hasSize(1);
        assertThat(first.report().reason()).contains("MODEL_CALL_TIMEOUT");

        clock.advance(Duration.ofSeconds(29));
        PassageReranker.Outcome skipped = reranker.rerank("q", pool, RetrievalSettings.defaults(), CONTEXT);
        assertThat(gateway.calls).hasSize(1); // no second call
        assertThat(skipped.pool()).isSameAs(pool);
        assertThat(skipped.report().requested()).isTrue();
        assertThat(skipped.report().applied()).isFalse();
        assertThat(skipped.report().reason()).startsWith("reranker paused after a failure").contains("MODEL_CALL_TIMEOUT");

        clock.advance(Duration.ofSeconds(2)); // 31 s after the failure: the window is over
        gateway.callFails = null;
        gateway.scorer = call -> new double[] {0.1, 0.9, 0.2, 0.3};
        PassageReranker.Outcome closed = reranker.rerank("q", pool, RetrievalSettings.defaults(), CONTEXT);
        assertThat(gateway.calls).hasSize(2);
        assertThat(closed.report().applied()).isTrue();

        reranker.rerank("q", pool, RetrievalSettings.defaults(), CONTEXT); // and it stays closed
        assertThat(gateway.calls).hasSize(3);
    }

    @Test
    void aFailedCallAfterTheWindowOpensItAgain() {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = failure("MODEL_CALL_FAILED");
        Clock clock = new Clock();
        PassageReranker reranker = new PassageReranker(gateway, properties(null, 60, 4000), clock);

        reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);
        clock.advance(Duration.ofSeconds(31));
        reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);
        reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);

        assertThat(gateway.calls).hasSize(2); // the second search tried again, the third was paused
    }

    @Test
    void aRejectedKeyOrAnOversizedRequestDoesNotOpenTheBreaker() {
        for (String code : List.of("VENDOR_AUTH_FAILED", "MODEL_REQUEST_TOO_LARGE", "MODEL_REQUEST_REJECTED")) {
            FakeGateway gateway = new FakeGateway();
            gateway.callFails = failure(code);
            PassageReranker reranker = new PassageReranker(gateway, properties(null, 60, 4000), new Clock());

            reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);
            reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);

            assertThat(gateway.calls).as(code).hasSize(2);
        }
    }

    @Test
    void aSearchThatSwitchesTheRerankerOffIsNotHeldByTheBreaker() {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = failure("MODEL_CALL_TIMEOUT");
        PassageReranker reranker = new PassageReranker(gateway, properties(null, 60, 4000), new Clock());
        reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT);

        PassageReranker.Outcome off = reranker.rerank("q", pool(3), new RetrievalPatchHelper().withRerank(false), CONTEXT);

        assertThat(off.report().requested()).isFalse();
        assertThat(off.report().reason()).isNull();
    }

    @Test
    void theBreakerIsSafeUnderConcurrentSearches() throws Exception {
        FakeGateway gateway = new FakeGateway();
        gateway.callFails = failure("MODEL_CALL_TIMEOUT");
        PassageReranker reranker = new PassageReranker(gateway, properties(null, 60, 4000), new Clock());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<PassageReranker.Outcome>> results = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                results.add(executor.submit(() -> reranker.rerank("q", pool(3), RetrievalSettings.defaults(), CONTEXT)));
            }
            for (var result : results) {
                assertThat(result.get().report().applied()).isFalse();
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(gateway.calls.size()).isBetween(1, 8); // only calls already in flight when it opened, not one per search
    }

    // ----- the setting

    @Test
    void switchedOffByTheConfigurationOrTheSearchMeansNoCall() {
        FakeGateway gateway = new FakeGateway();
        List<Passage> pool = pool(5);

        PassageReranker.Outcome configuredOff = run(gateway, properties(false, 60, 4000), pool,
                RetrievalSettings.defaults());
        PassageReranker.Outcome searchOff = run(gateway, properties(true, 60, 4000), pool,
                new RetrievalPatchHelper().withRerank(false));
        PassageReranker.Outcome searchOffByDefaultConfig = run(gateway, properties(null, 60, 4000), pool,
                new RetrievalPatchHelper().withRerank(false));

        assertThat(gateway.calls).isEmpty();
        for (PassageReranker.Outcome outcome : List.of(configuredOff, searchOff, searchOffByDefaultConfig)) {
            assertThat(outcome.pool()).isSameAs(pool);
            assertThat(outcome.report().requested()).isFalse();
        }
    }

    @Test
    void aSearchCanSwitchOnWhatTheConfigurationSwitchedOff() {
        FakeGateway gateway = new FakeGateway();

        PassageReranker.Outcome outcome = run(gateway, properties(false, 60, 4000), pool(3),
                new RetrievalPatchHelper().withRerank(true));

        assertThat(gateway.calls).hasSize(1);
        assertThat(outcome.report().applied()).isTrue();
    }

    /** Settings with only the {@code rerank} flag set. */
    private static final class RetrievalPatchHelper {
        RetrievalSettings withRerank(boolean rerank) {
            return new com.personallibrary.retrieval.RetrievalPatch(null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, rerank).applyTo(RetrievalSettings.defaults());
        }
    }
}
