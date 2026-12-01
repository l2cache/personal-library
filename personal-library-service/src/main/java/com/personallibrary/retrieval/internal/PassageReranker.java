package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * request, a timeout). A reranker that cannot run never fails the search: the pool is returned in the fused order and the
 * report says why.
 */
@Component
class PassageReranker {

    private static final Logger log = LoggerFactory.getLogger(PassageReranker.class);

    /** @param pool the passages to continue with, in the order the search goes on with */
    record Outcome(List<Passage> pool, RerankReport report) {
    }

    private final RerankGateway gateway;
    private final RerankProperties properties;

    PassageReranker(RerankGateway gateway, RerankProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    Outcome rerank(String query, List<Passage> pool, RetrievalSettings settings, CallContext context) {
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
            // Voyage counts the query once per document; a character is at most one token, three are a safe bound
            long next = chars + text.length() + query.length();
            if (next / 3 > limits.maxRequestTokens()) {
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
            String reason = e instanceof ModelException m ? m.code() + ": " + m.getMessage()
                    : e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("The reranker failed, the passages stay in the fused order: {}", reason);
            return new Outcome(pool, new RerankReport(true, false, reason, count, truncated, model, null, ms(started)));
        }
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
