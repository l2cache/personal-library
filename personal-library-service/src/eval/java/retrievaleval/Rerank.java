package retrievaleval;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/** The reranker: a backend (Voyage, or the offline stub) behind a cache of (query, document) scores. */
final class Rerank {

    /** @param scores one relevance score per document, in the order given */
    record Answer(double[] scores, long tokens, long millis) {
    }

    interface Backend {
        Answer rerank(String query, List<String> documents);
    }

    /** Scores and the call time recorded when they were produced. */
    record Scores(double[] scores, long callMillis) {
    }

    /**
     * Voyage {@code POST /v1/rerank}. The key goes only to the host given (the official one in production; tests give a
     * local server) and a redirect is never followed.
     */
    static final class Voyage implements Backend {
        static final String OFFICIAL = "https://api.voyageai.com";
        private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15)).build();
        private final String baseUrl;
        private final String apiKey;
        private final String model;
        private final long backoffMillis;

        Voyage(String baseUrl, String apiKey, String model, long backoffMillis) {
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.model = model;
            this.backoffMillis = backoffMillis;
        }

        @Override
        public Answer rerank(String query, List<String> documents) {
            String body = Json.write(java.util.Map.of("query", query, "documents", documents, "model", model,
                    "truncation", false));
            long started = System.nanoTime();
            for (int attempt = 0;; attempt++) {
                try {
                    HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/rerank"))
                            .timeout(Duration.ofSeconds(120)).header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(), HttpResponse.BodyHandlers.ofString());
                    int status = response.statusCode();
                    if (status == 429 || status >= 500) {
                        if (attempt >= 5) {
                            throw new IllegalStateException("Voyage rerank failed with HTTP " + status + " after retries");
                        }
                        Thread.sleep(backoffMillis * (1L << attempt));
                        continue;
                    }
                    if (status >= 300) {
                        // 3xx is refused (never followed); 4xx is a final error. The body is not echoed: it may quote input.
                        throw new IllegalStateException("Voyage rerank answered HTTP " + status);
                    }
                    JsonNode json = Json.tree(response.body());
                    JsonNode data = json.has("data") ? json.get("data") : json.get("results");
                    if (data == null || !data.isArray()) {
                        throw new IllegalStateException("Voyage rerank answered without a result list");
                    }
                    double[] scores = new double[documents.size()];
                    java.util.Arrays.fill(scores, Double.NaN);
                    for (JsonNode item : data) {
                        scores[item.get("index").asInt()] = item.get("relevance_score").asDouble();
                    }
                    for (double s : scores) {
                        if (Double.isNaN(s)) {
                            throw new IllegalStateException("Voyage rerank left a document without a score");
                        }
                    }
                    JsonNode usage = json.has("usage") ? json.get("usage") : json;
                    long tokens = usage.has("total_tokens") ? usage.get("total_tokens").asLong() : 0;
                    return new Answer(scores, tokens, (System.nanoTime() - started) / 1_000_000);
                } catch (IOException e) {
                    if (attempt >= 5) {
                        throw new java.io.UncheckedIOException(e);
                    }
                    sleep(backoffMillis * (1L << attempt));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }

        private static void sleep(long millis) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** Offline reranker: the share of the query's words (4 letters or more) that the document contains. */
    static final class Stub implements Backend {
        @Override
        public Answer rerank(String query, List<String> documents) {
            Set<String> words = words(query);
            double[] scores = new double[documents.size()];
            long tokens = query.length() / 4 * documents.size();
            for (int i = 0; i < scores.length; i++) {
                Set<String> doc = words(documents.get(i));
                long hit = words.stream().filter(doc::contains).count();
                scores[i] = words.isEmpty() ? 0 : hit / (double) words.size();
                tokens += documents.get(i).length() / 4;
            }
            return new Answer(scores, tokens, 1);
        }

        private static Set<String> words(String text) {
            Set<String> set = new HashSet<>();
            for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                if (w.length() >= 4) {
                    set.add(w);
                }
            }
            return set;
        }
    }

    private final Backend backend;
    private final FileCache cache;
    private final Ledger ledger;
    private final Budget budget;
    private final EvalConfig config;
    private final String model;

    Rerank(Backend backend, FileCache cache, Ledger ledger, Budget budget, EvalConfig config, String model) {
        this.backend = backend;
        this.cache = cache;
        this.ledger = ledger;
        this.budget = budget;
        this.config = config;
        this.model = model;
    }

    /**
     * Scores {@code documents} for the query. A reranker scores each (query, document) pair on its own, so a score is
     * cached per pair and a document that another variant already had scored for this query costs nothing.
     */
    Scores scores(String phase, String query, List<String> documents) {
        double[] scores = new double[documents.size()];
        List<Integer> missing = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        long callMillis = 0;
        for (int i = 0; i < documents.size(); i++) {
            String key = Json.hashOf("rerank", model, query, documents.get(i));
            keys.add(key);
            Optional<FileCache.Entry> hit = cache.get(phase, key);
            if (hit.isPresent()) {
                scores[i] = Double.parseDouble(hit.get().output());
                callMillis = Math.max(callMillis, hit.get().latencyMs());
                ledger.record(phase, true, hit.get().inputTokens(), 0, hit.get().usd());
            } else {
                missing.add(i);
            }
        }
        if (!missing.isEmpty()) {
            List<String> docs = missing.stream().map(documents::get).toList();
            long estimated = (Tokens.estimate(query) + 8) * docs.size() + docs.stream().mapToLong(d -> Tokens.estimate(d) + 8).sum();
            double worst = estimated * config.price(model).input / 1e6;
            budget.reserve(worst);
            Answer answer;
            try {
                answer = backend.rerank(query, docs);
            } catch (RuntimeException e) {
                budget.release(worst);
                throw e;
            }
            double usd = answer.tokens() * config.price(model).input / 1e6;
            budget.settle(worst, usd);
            callMillis = Math.max(callMillis, answer.millis());
            for (int n = 0; n < missing.size(); n++) {
                int i = missing.get(n);
                scores[i] = answer.scores()[n];
                long tokens = answer.tokens() / missing.size();
                double share = usd / missing.size();
                cache.put(phase, keys.get(i), new FileCache.Entry(Double.toString(scores[i]), tokens, 0, share,
                        model, answer.millis()));
                ledger.record(phase, false, tokens, 0, share);
            }
        }
        return new Scores(scores, callMillis);
    }
}
