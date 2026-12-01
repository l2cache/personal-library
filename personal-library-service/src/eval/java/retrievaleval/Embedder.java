package retrievaleval;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;

/**
 * Embeddings through the application's {@link EmbeddingGateway} in the space of the library (the same vendor and model
 * as production, so vectors are comparable with the stored ones). One cache entry per text, so a crash or a changed
 * text costs exactly the texts concerned.
 */
final class Embedder {

    private final EmbeddingGateway gateway;
    private final FileCache cache;
    private final Ledger ledger;
    private final Budget budget;
    private final EvalConfig config;
    private final String vendor;
    private final String model;
    private final boolean stubProfile;

    Embedder(EmbeddingGateway gateway, FileCache cache, Ledger ledger, Budget budget, EvalConfig config, String vendor,
            String model, boolean stubProfile) {
        this.stubProfile = stubProfile;
        this.gateway = gateway;
        this.cache = cache;
        this.ledger = ledger;
        this.budget = budget;
        this.config = config;
        this.vendor = vendor;
        this.model = model;
    }

    /** One vector per text, in order. */
    List<float[]> embed(String phase, List<String> texts, EmbeddingGateway.Purpose purpose) {
        float[][] result = new float[texts.size()][];
        List<Integer> missing = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            String key = key(vendor, model, purpose, texts.get(i));
            keys.add(key);
            Optional<FileCache.Entry> hit = cache.get(phase, key);
            if (hit.isPresent()) {
                FileCache.Entry e = hit.get();
                result[i] = decode(e.output());
                ledger.record(phase, true, e.inputTokens(), 0, e.usd());
            } else {
                missing.add(i);
            }
        }
        if (!missing.isEmpty()) {
            EmbeddingGateway.Limits limits = gateway.limits(vendor, model);
            int maxTexts = Math.max(1, Math.min(limits.maxTexts(), 128));
            long maxTokens = Math.max(1000, limits.maxRequestTokens() / 2);
            List<List<Integer>> batches = new ArrayList<>();
            List<Integer> current = new ArrayList<>();
            long tokens = 0;
            for (int i : missing) {
                long est = estimate(texts.get(i));
                if (!current.isEmpty() && (current.size() >= maxTexts || tokens + est > maxTokens)) {
                    batches.add(current);
                    current = new ArrayList<>();
                    tokens = 0;
                }
                current.add(i);
                tokens += est;
            }
            batches.add(current);
            Par.map(batches, config.concurrency, batch -> {
                runBatch(phase, purpose, texts, keys, batch, result);
                return 0;
            });
        }
        List<float[]> out = new ArrayList<>();
        for (float[] v : result) {
            out.add(v);
        }
        return out;
    }

    private void runBatch(String phase, EmbeddingGateway.Purpose purpose, List<String> texts, List<String> keys,
            List<Integer> batch, float[][] result) {
        long estimated = batch.stream().mapToLong(i -> estimate(texts.get(i))).sum();
        double worst = estimated * config.price(model).input / 1e6;
        budget.reserve(worst);
        EmbeddingGateway.Result answer;
        long started = System.nanoTime();
        try {
            answer = gateway.embed(new EmbeddingGateway.Call(vendor, model, batch.stream().map(texts::get).toList(),
                    purpose, CallContext.of("eval." + phase)));
        } catch (RuntimeException e) {
            budget.release(worst);
            throw e;
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (!stubProfile && answer.model() != null && !vendor.equals(answer.model().vendor())) {
            budget.release(worst);
            throw new IllegalStateException("Embeddings of " + vendor + "/" + model + " were answered by " + answer.model().vendor()
                    + "/" + answer.model().model() + ": the vectors would not be in the space of the library. Set the missing API key.");
        }
        long total = answer.usage() != null && answer.usage().input() != null ? answer.usage().input() : estimated;
        double usd = total * config.price(model).input / 1e6;
        budget.settle(worst, usd);
        long chars = batch.stream().mapToLong(i -> Math.max(1, texts.get(i).length())).sum();
        for (int n = 0; n < batch.size(); n++) {
            int i = batch.get(n);
            float[] vector = answer.vectors().get(n);
            result[i] = vector;
            double share = Math.max(1, texts.get(i).length()) / (double) chars;
            long tokens = Math.round(total * share);
            double cost = usd * share;
            cache.put(phase, keys.get(i), new FileCache.Entry(encode(vector), tokens, 0, cost, vendor + "/" + model, ms));
            ledger.record(phase, false, tokens, 0, cost);
        }
    }

    /** The cache key of one text. */
    static String key(String vendor, String model, EmbeddingGateway.Purpose purpose, String text) {
        return Json.hashOf("embed", vendor, model, purpose, text);
    }

    private static long estimate(String text) {
        return Tokens.estimate(text) + 8;
    }

    static String encode(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * 4);
        for (float f : vector) {
            buffer.putFloat(f);
        }
        return Base64.getEncoder().encodeToString(buffer.array());
    }

    static float[] decode(String text) {
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(text));
        float[] vector = new float[buffer.remaining() / 4];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = buffer.getFloat();
        }
        return vector;
    }
}
