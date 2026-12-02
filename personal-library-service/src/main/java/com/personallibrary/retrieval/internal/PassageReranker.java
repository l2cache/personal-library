package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.RerankGateway;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.RetrievalResult.RerankReport;
import com.personallibrary.retrieval.RetrievalSettings;

/**
 * Orders the best candidates of the fused pool by a reranking model's relevance scores, which replace the fused scores.
 * The input of the model is bounded (passages cut to a maximum length, at most the vendor's documents and tokens per
 * request, a timeout). Nothing that goes wrong here fails a search: the pool is returned in the fused order and the report
 * says why.
 *
 * <p>A small circuit breaker keeps a vendor that is down from costing every search the timeout: after a call fails by
 * timeout, server error or I/O failure the reranker is skipped for {@code pause} (the report says "reranker paused after
 * a failure"), then the next search tries again. The state is one value in memory, shared by all threads and lost at a
 * restart.
 */
@Component
class PassageReranker {

    private static final Logger log = LoggerFactory.getLogger(PassageReranker.class);

    /** Error codes of a vendor that is not answering (as opposed to a request or a key that is wrong). */
    private static final Set<String> TRIPPING_CODES = Set.of("MODEL_CALL_TIMEOUT", "MODEL_CALL_FAILED");

    static final String PAUSED = "reranker paused after a failure";

    /** @param pool the passages to continue with, in the order the search goes on with */
    record Outcome(List<Passage> pool, RerankReport report) {
    }

    /** The reranker is skipped until {@code untilNanos} (on the breaker's clock); {@code cause} is the failure that opened it. */
    private record Pause(long untilNanos, String cause) {
    }

    private final RerankGateway gateway;
    private final RerankProperties properties;
    private final LongSupplier nanoClock;
    private final AtomicReference<Pause> pause = new AtomicReference<>();

    @Autowired
    PassageReranker(RerankGateway gateway, RerankProperties properties) {
        this(gateway, properties, System::nanoTime);
    }

    PassageReranker(RerankGateway gateway, RerankProperties properties, LongSupplier nanoClock) {
        this.gateway = gateway;
        this.properties = properties;
        this.nanoClock = nanoClock;
    }

    Outcome rerank(String query, List<Passage> pool, RetrievalSettings settings, CallContext context) {
        try {
            return attempt(query, pool, settings, context);
        } catch (RuntimeException e) {
            // whatever else goes wrong (resolving, limits, building the request, reading the answer): the search goes on
            String reason = describe(e);
            log.warn("The reranker failed, the passages stay in the fused order: {}", reason);
            return new Outcome(pool, new RerankReport(true, false, reason, 0, 0, properties.model(), null, 0));
        }
    }

    private Outcome attempt(String query, List<Passage> pool, RetrievalSettings settings, CallContext context) {
        Boolean asked = settings.rerank() != null ? settings.rerank() : properties.enabled();
        if (Boolean.FALSE.equals(asked)) {
            return new Outcome(pool, RerankReport.off());
        }
        String vendor = properties.vendor();
        String model = properties.model();
        String unavailable = null;
        try {
            gateway.resolve(vendor, model);
        } catch (ModelException e) {
            unavailable = e.code() + ": " + e.getMessage();
        }
        if (asked == null && unavailable != null) {
            return new Outcome(pool, RerankReport.off()); // on by default only where the reranker can be called
        }
        if (unavailable != null) {
            log.warn("The reranker is unavailable: {}", unavailable);
            return new Outcome(pool, new RerankReport(true, false, unavailable, 0, 0, model, null, 0));
        }
        if (pool.size() < 2) {
            return new Outcome(pool, new RerankReport(true, true, null, pool.size(), 0, model, null, 0));
        }
        Pause paused = pause.get();
        if (paused != null) {
            if (nanoClock.getAsLong() - paused.untilNanos() < 0) {
                return new Outcome(pool, new RerankReport(true, false, PAUSED + ": " + paused.cause(), 0, 0, model, null,
                        0));
            }
            pause.compareAndSet(paused, null);
        }

        RerankGateway.Limits limits = gateway.limits(vendor, model);
        int count = Math.min(Math.min(properties.candidates(), pool.size()), limits.maxDocuments());
        List<String> documents = new ArrayList<>();
        List<String> references = new ArrayList<>();
        int truncated = 0;
        long chars = 0;
        for (int i = 0; i < count; i++) {
            String text = pool.get(i).text();
            boolean cut = text.length() > properties.maxDocumentChars();
            if (cut) {
                text = cut(text, properties.maxDocumentChars());
            }
            // Voyage counts the query once per document. A token is at least one character, so the characters are an
            // upper bound of the tokens.
            long next = chars + text.length() + query.length();
            if (next > limits.maxRequestTokens()) {
                break;
            }
            chars = next;
            truncated += cut ? 1 : 0;
            documents.add(text);
            references.add(pool.get(i).chunkId().toString());
        }
        count = documents.size();
        long started = System.nanoTime();
        try {
            RerankGateway.Result result = gateway.rerank(new RerankGateway.Call(vendor, model, query, documents,
                    new CallContext(context.traceId(), "SEARCH_RERANK", context.bookId(), context.conversationId(),
                            context.messageId(), context.parentCallId()), properties.timeout(), references));
            double[] scores = result.scores();
            if (scores.length != count || Arrays.stream(scores).anyMatch(s -> Double.isNaN(s) || Double.isInfinite(s))) {
                throw new IllegalStateException("The reranker gave " + scores.length + " scores for " + count
                        + " passages, or a score that is not a number");
            }
            Integer[] order = IntStream.range(0, count).boxed().toArray(Integer[]::new);
            Arrays.sort(order, Comparator.<Integer>comparingDouble(i -> -scores[i]).thenComparingInt(i -> i));
            List<Passage> ordered = new ArrayList<>(pool.size());
            for (int i : order) {
                ordered.add(pool.get(i).withScore(scores[i]));
            }
            ordered.addAll(pool.subList(count, pool.size())); // beyond the candidates: after them, in the fused order
            return new Outcome(ordered, new RerankReport(true, true, null, count, truncated, result.model().model(),
                    result.callId(), ms(started)));
        } catch (RuntimeException e) {
            String reason = describe(e);
            if (e instanceof ModelException m && TRIPPING_CODES.contains(m.code()) && !properties.pause().isZero()) {
                pause.set(new Pause(nanoClock.getAsLong() + properties.pause().toNanos(), reason));
                log.warn("The reranker is skipped for {} after: {}", properties.pause(), reason);
            } else {
                log.warn("The reranker failed, the passages stay in the fused order: {}", reason);
            }
            return new Outcome(pool, new RerankReport(true, false, reason, count, truncated, model, null, ms(started)));
        }
    }

    private static String describe(RuntimeException e) {
        return e instanceof ModelException m ? m.code() + ": " + m.getMessage()
                : e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    /** At most {@code max} UTF-16 units, never between the two halves of a surrogate pair. */
    static String cut(String text, int max) {
        int end = max;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static long ms(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
