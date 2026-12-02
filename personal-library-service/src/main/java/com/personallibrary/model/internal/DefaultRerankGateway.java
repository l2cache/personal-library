package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.RerankGateway;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.shared.SafeText;

/**
 * Scores documents and logs one {@code RERANK} row per request, including a request that fails before the vendor. The
 * row holds the query and the documents (the caller bounds them), the scores in {@code result} and the token usage the
 * vendor reported.
 */
@Component
class DefaultRerankGateway implements RerankGateway {

    private static final Logger log = LoggerFactory.getLogger(DefaultRerankGateway.class);

    private final ModelResolver resolver;
    private final VendorRegistry vendors;
    private final LlmCallLog callLog;
    private final boolean verbatim;

    DefaultRerankGateway(ModelResolver resolver, VendorRegistry vendors, LlmCallLog callLog,
            com.personallibrary.model.RawCaptureProperties rawCapture) {
        this.verbatim = rawCapture.storeEmbeddingPayloads();
        this.resolver = resolver;
        this.vendors = vendors;
        this.callLog = callLog;
    }

    @Override
    public ResolvedModel resolve(String vendor, String model) {
        return resolver.resolve(ModelRole.RERANKING, vendor, model, ModelOverride.NONE);
    }

    /**
     * Voyage rerank-2.5 and its lite model take 1,000 documents and 600K tokens per request; an older or unknown model
     * is held to the smallest known limit (https://docs.voyageai.com/reference/reranker-api).
     */
    @Override
    public Limits limits(String vendor, String model) {
        if ("voyage".equals(vendor) && model != null && model.startsWith("rerank-2.5")) {
            return new Limits(1000, 600_000);
        }
        return new Limits(1000, 300_000);
    }

    @Override
    public Result rerank(Call call) {
        Instant started = Instant.now();
        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.RERANKING, "RERANK",
                new ResolvedModel(String.valueOf(call.vendor()), String.valueOf(call.model()),
                        String.valueOf(call.vendor()), String.valueOf(call.model()), "unresolved", null));
        entry.startedAt = started;
        entry.request.put("query", call.query());
        entry.request.put("documentCount", call.documents().size());
        entry.request.put("documents", verbatim ? call.documents() : documents(call));
        try {
            return execute(call, entry, started);
        } catch (RuntimeException e) {
            if (entry.logged) {
                throw e;
            }
            RuntimeException original = e;
            if (e instanceof VendorFailure failed) {
                entry.rawResponse(compact(failed.raw(), call));
                original = failed.original();
            }
            ModelException failure = VendorErrors.translate(original);
            entry.timing(started, Instant.now()).failed(LlmCallEntry.describe(failure));
            entry.logged = true;
            callLog.writeQuietly(entry);
            log.warn("Rerank call {} failed: {}", entry.id, failure.getMessage());
            throw failure;
        }
    }

    private Result execute(Call call, LlmCallEntry entry, Instant started) {
        ResolvedModel resolved = resolver.resolve(ModelRole.RERANKING, call.vendor(), call.model(),
                ModelOverride.NONE);
        entry.model = resolved;
        entry.parameter("source", resolved.source());
        if (resolved.substituted()) {
            entry.parameter("substitution", resolved.substitutionReason());
        }
        Limits limits = limits(call.vendor(), call.model());
        if (call.documents().isEmpty() || call.documents().size() > limits.maxDocuments()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_TOO_LARGE",
                    "A rerank request holds 1 to " + limits.maxDocuments() + " documents, not " + call.documents().size());
        }
        // Voyage counts the query once per document. A token is at least one character, so the characters are an upper
        // bound of the tokens.
        long chars = (long) call.query().length() * call.documents().size()
                + call.documents().stream().mapToLong(String::length).sum();
        if (chars > limits.maxRequestTokens()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_TOO_LARGE",
                    "The rerank request is larger than " + limits.maxRequestTokens() + " tokens");
        }
        RerankVendor.Response response = vendors.rerank(resolved.vendor()).rerank(resolved.model(),
                SafeText.forVendor(call.query()), SafeText.forVendor(call.documents()), call.timeout());
        Instant finished = Instant.now();
        entry.timing(started, finished).succeeded(compact(response.raw(), call), Map.of("scores", response.scores()), null,
                response.usage(), response.answeringModel());
        entry.logged = true;
        var callId = callLog.writeQuietly(entry);
        return new Result(callId, response.scores(), response.usage(), resolved,
                finished.toEpochMilli() - started.toEpochMilli());
    }

    /** The documents as the call log shows them: each one with a reference as {@code {chars, sha256, ref}}. */
    private static List<Object> documents(Call call) {
        List<Object> documents = new java.util.ArrayList<>();
        for (int i = 0; i < call.documents().size(); i++) {
            documents.add(EmbeddingPayloads.input(call.documents().get(i), call.reference(i)));
        }
        return documents;
    }

    /** The vendor exchange with the documents of each request reduced like {@link #documents}. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> compact(Map<String, Object> raw, Call call) {
        if (verbatim || raw == null || !(raw.get(LlmCallEntry.VENDOR_REQUESTS) instanceof List<?> requests)) {
            return raw;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>(raw);
        List<Object> compacted = new java.util.ArrayList<>();
        for (Object request : requests) {
            if (request instanceof Map<?, ?> body && body.get("documents") instanceof List<?>) {
                Map<String, Object> copy = new java.util.LinkedHashMap<>((Map<String, Object>) body);
                copy.put("documents", documents(call));
                compacted.add(copy);
            } else {
                compacted.add(request);
            }
        }
        out.put(LlmCallEntry.VENDOR_REQUESTS, compacted);
        return out;
    }
}
