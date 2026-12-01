package com.personallibrary.model.internal;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.StubReranker;
import com.personallibrary.model.StubResponder;
import com.personallibrary.model.TokenUsage;

/**
 * The offline vendor: answers come from {@link StubResponder} beans, embeddings are hashed bags of words. Deterministic,
 * needs no key, used by every automated test and the end-to-end stack.
 */
final class StubVendor implements GenerationVendor, EmbeddingVendor, RerankVendor {

    static final String KEY = "stub";
    static final String MODEL = "stub";

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    private final Map<String, StubResponder> responders = new HashMap<>();

    private final StubReranker reranker;

    StubVendor(List<StubResponder> beans) {
        this(beans, List.of());
    }

    StubVendor(List<StubResponder> beans, List<StubReranker> rerankers) {
        if (rerankers.size() > 1) {
            throw new IllegalStateException("More than one StubReranker bean");
        }
        this.reranker = rerankers.isEmpty() ? null : rerankers.get(0);
        for (StubResponder responder : beans) {
            StubResponder previous = responders.put(responder.promptId(), responder);
            if (previous != null) {
                throw new IllegalStateException("Two stub responders for prompt " + responder.promptId());
            }
        }
    }

    boolean hasResponder(String promptId) {
        return responders.containsKey(promptId);
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public GenerationVendor.Response call(GenerationVendor.Request request) {
        StubResponder responder = responders.get(request.promptId());
        if (responder == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "STUB_RESPONDER_MISSING",
                    "No stub responder for prompt " + request.promptId());
        }
        String text = responder.respond(new StubResponder.Request(request.promptId(), request.variables(),
                request.system(), request.user(), request.outputSchemaJson(), request.tools(),
                request.attachments()));
        String finishReason = responder.finishReason(new StubResponder.Request(request.promptId(),
                request.variables(), request.system(), request.user(), request.outputSchemaJson(), request.tools(),
                request.attachments()), text);
        int in = estimateTokens(request.system()) + estimateTokens(request.user());
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("model", MODEL);
        raw.put("finishReason", finishReason);
        raw.put("text", text);
        Map<String, Object> sent = new LinkedHashMap<>();
        sent.put("stub", true);
        sent.put("model", request.model());
        sent.put("system", request.system());
        sent.put("user", request.user());
        if (!request.attachments().isEmpty()) {
            sent.put("attachments", request.attachments().stream().map(a -> a.describe()).toList());
        }
        return new GenerationVendor.Response(text, TokenUsage.of(in, estimateTokens(text)), MODEL, finishReason,
                RawExchange.synthetic(sent, raw, raw));
    }

    @Override
    public GenerationVendor.Response stream(GenerationVendor.Request request, Consumer<String> sink) {
        GenerationVendor.Response response = call(request);
        Matcher m = Pattern.compile("\\S+\\s*").matcher(response.text());
        while (m.find()) {
            sink.accept(m.group());
        }
        return response;
    }

    @Override
    public EmbeddingVendor.Response embed(String model, Integer dimensions, List<String> texts,
            EmbeddingGateway.Purpose purpose) {
        int dims = dimensions == null ? 1024 : dimensions;
        List<float[]> vectors = texts.stream().map(t -> embedOne(t, dims)).toList();
        int tokens = texts.stream().mapToInt(StubVendor::estimateTokens).sum();
        Map<String, Object> raw = Map.of("model", MODEL, "count", vectors.size(), "dimensions", dims);
        return new EmbeddingVendor.Response(vectors, dims, new TokenUsage(tokens, null, null, null, null), MODEL,
                RawExchange.synthetic(Map.of("stub", true, "model", model, "input", texts), raw, raw));
    }

    /** The scripted scores, or the order given: the first document scores highest. */
    @Override
    public RerankVendor.Response rerank(String model, String query, List<String> documents,
            java.time.Duration timeout) {
        double[] scores = reranker == null ? null : reranker.score(query, documents);
        if (scores != null) {
            if (scores.length != documents.size()) {
                throw new IllegalStateException("The StubReranker gave " + scores.length + " scores for "
                        + documents.size() + " documents");
            }
        } else {
            scores = new double[documents.size()];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = 1.0 - i / (double) Math.max(1, scores.length);
            }
        }
        int tokens = estimateTokens(query) * documents.size() + documents.stream().mapToInt(StubVendor::estimateTokens).sum();
        Map<String, Object> raw = Map.of("model", MODEL, "count", scores.length);
        return new RerankVendor.Response(scores, new TokenUsage(tokens, null, null, null, null), MODEL,
                RawExchange.synthetic(Map.of("stub", true, "model", model, "query", query, "documents", documents),
                        raw, raw));
    }

    /** Words and word pairs hashed into a unit vector: texts that share words are close in cosine distance. */
    static float[] embedOne(String text, int dims) {
        float[] vector = new float[dims];
        String previous = null;
        Matcher m = WORD.matcher(text.toLowerCase());
        while (m.find()) {
            String word = m.group();
            add(vector, word, 1f);
            if (previous != null) {
                add(vector, previous + " " + word, 0.5f);
            }
            previous = word;
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        if (norm == 0) {
            vector[0] = 1f;
            return vector;
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < dims; i++) {
            vector[i] *= scale;
        }
        return vector;
    }

    private static void add(float[] vector, String feature, float weight) {
        int h = fnv(feature);
        int index = Math.floorMod(h, vector.length);
        float sign = (fnv(feature + "#") & 1) == 0 ? 1f : -1f;
        vector[index] += sign * weight;
    }

    private static int fnv(String s) {
        int hash = 0x811c9dc5;
        for (int i = 0; i < s.length(); i++) {
            hash ^= s.charAt(i);
            hash *= 0x01000193;
        }
        return hash;
    }

    static int estimateTokens(String text) {
        return text == null ? 0 : Math.max(1, text.length() / 4);
    }
}
