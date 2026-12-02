package retrievaleval;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Everything the owner may tune, with defaults. A JSON file ({@code --config}) overrides single fields; the prices are
 * the table the dry run and the spend cap use (USD per million tokens) and must be checked against the vendors' price
 * pages before a run.
 */
public class EvalConfig {

    /** Target and hard minimum of delivered questions of one type. */
    public static class Quota {
        public int target;
        public int minimum;

        public Quota() {
        }

        Quota(int target, int minimum) {
            this.target = target;
            this.minimum = minimum;
        }
    }

    /** USD per million tokens; {@code output} is 0 for embeddings and rerankers. */
    public static class Price {
        public double input;
        public double output;

        public Price() {
        }

        Price(double input, double output) {
            this.input = input;
            this.output = output;
        }
    }

    public long seed = 20260601L;

    /**
     * Only the strict measures (the source passage of each question): no judge, no second judge, no pooled measures, no
     * unanswerable questions. Set by {@code --strict-only}.
     */
    public boolean strictOnly = false;
    /**
     * Above 0: the questions of every type are written from the first N passages of the stratified order, and nothing else
     * is a source. The library that is indexed and searched stays whole. Set by {@code --source-passages}.
     */
    public int sourcePassages = 0;
    /** Where the cache of model results lives; null: {@code cache} under the output directory. Set by {@code --cache-dir}. */
    public String cacheDirectory = null;
    public int concurrency = 6;

    /** Quotas by type letter: 400 answerable questions in all (a-g), at least 40 per type a-e and 30 per f, g, h. */
    public Map<String, Quota> quotas = defaultQuotas();
    /** Candidates generated per delivered question, because validation and the judge drop some. */
    public double overgenerate = 1.6;
    /** Unanswerable candidates are dropped more often (the pooled judgments find an answer in some). */
    public double overgenerateUnanswerable = 2.2;
    /** Largest IDF-weighted lexical overlap with the source a paraphrased question may have. */
    public double paraphraseOverlapMax = 0.25;
    public int regenerateAttempts = 2;

    // models: test questions and their validation from Haiku (the owner's cost choice), generated index text from Haiku,
    // judging from Sonnet. Haiku questions favour V4 (doc2query, also Haiku): use --question-model for an unbiased V4 test.
    public String questionVendor = "anthropic";
    public String questionModel = "claude-haiku-5-5";
    public String indexVendor = "anthropic";
    public String indexModel = "claude-haiku-5-5";
    public String validatorVendor = "anthropic";
    public String validatorModel = "claude-haiku-5-5";
    public String judgeVendor = "anthropic";
    public String judgeModel = "claude-sonnet-5-5";
    public String judge2Vendor = "openai";
    public String judge2Model = "gpt-5.5";
    public String rerankModel = "rerank-2.5";

    /** Share of judgments, contexts or generated questions that may fail before the run is reported as degraded. */
    public double degradedShare = 0.01;
    /** Share above which the run stops. */
    public double abortShare = 0.05;

    public int candidates = 60;
    public int rerankCandidates = 60;

    /**
     * The variants to compute: null or empty is all of them. Entries are variant names, or the groups {@code all}, {@code basic}
     * (the variants of the first evaluation) and {@code r2} (the fusion options of recommendation R2 with their baselines B0 and
     * V3, and what the parity checks need). B0, B0.vec, B0.txt and CTRL are always computed. Set by {@code --variants}.
     */
    public java.util.List<String> variants = null;
    /** Weight of the vector leg against the full-text leg (weight 1) in the weighted reciprocal rank fusions R2.w2, R2.w3 and R2.w5. */
    public java.util.List<Double> fusionVectorWeights = new java.util.ArrayList<>(java.util.List.of(2.0, 3.0, 5.0));
    /** R2.shape: a query of at most this many distinct words and without a question mark is keyword-like. */
    public int shapeKeywordMaxTerms = 4;
    /** R2.shape weights of the vector and the full-text leg for a keyword-like query. */
    public double shapeKeywordVectorWeight = 1;
    public double shapeKeywordTextWeight = 3;
    /** R2.shape weights for any other (natural-language) query. */
    public double shapeQuestionVectorWeight = 3;
    public double shapeQuestionTextWeight = 1;
    /** R2.union: the pool is the first {@code unionVectorK} of the vector leg plus the first {@code unionTextK} of the full-text leg. */
    public int unionVectorK = 40;
    public int unionTextK = 20;
    public int poolDepth = 10;
    public int judgeBatch = 10;
    public double judge2Fraction = 0.15;
    public int spotCheckSize = 50;
    public int doc2queryMin = 3;
    public int doc2queryMax = 5;
    /** Characters of each neighbouring passage given to the contextualiser when the section has no summary. */
    public int neighbourChars = 600;
    public int maxPassageChars = 4000;
    /** Passages the relevance filter judges and results it returns (production defaults). */
    public int filterCandidates = 20;
    public int limit = 10;
    /** Questions timed one at a time at the end of a run (latency is not measured under concurrency). */
    public int latencyQuestions = 50;

    public int bootstrapResamples = 10_000;
    public int permutations = 10_000;
    public double confidence = 0.95;
    /** Extrapolation target of the index-time cost. */
    public long extrapolatePassages = 400_000;

    // dry-run assumptions for what depends on earlier results
    public int expectedPoolSize = 40;
    public int questionOutputTokens = 80;
    public int validateOutputTokens = 90;
    public int contextOutputTokens = 90;
    public int doc2queryOutputTokens = 160;
    public int judgeOutputTokensPerPassage = 40;
    public double regenerationRate = 0.5;
    /** Input tokens assumed for one relevance decision of a passage in the dry run and the reservation; the report uses the measured usage. */
    public int decisionInputTokens = 900;

    /**
     * USD per million tokens by model. A {@code prices} map in the configuration file is merged into these defaults: it adds
     * models and replaces the price of the models it names, and leaves the others as they are.
     */
    @com.fasterxml.jackson.annotation.JsonMerge
    public Map<String, Price> prices = defaultPrices();
    /** Used for a model that is not in the table (and listed as a warning). */
    public Price fallbackPrice = new Price(15, 75);

    static Map<String, Quota> defaultQuotas() {
        Map<String, Quota> q = new LinkedHashMap<>();
        for (String letter : new String[] {"a", "b", "c", "d", "e"}) {
            q.put(letter, new Quota(60, 40));
        }
        q.put("f", new Quota(50, 30));
        q.put("g", new Quota(50, 30));
        q.put("h", new Quota(40, 30));
        return q;
    }

    static Map<String, Price> defaultPrices() {
        Map<String, Price> p = new LinkedHashMap<>();
        // Anthropic first-party list prices (USD per million tokens, Haiku for prompts up to 100K tokens); check them against
        // the vendors' pages before a run
        p.put("claude-haiku-5-5", new Price(0.10, 0.50));
        p.put("claude-sonnet-5-5", new Price(2, 10));
        p.put("claude-opus-5-5", new Price(4, 20));
        p.put("gpt-5.5", new Price(2.5, 15));
        p.put("gpt-6-luna", new Price(0.5, 2));
        p.put("voyage-4", new Price(0.06, 0));
        p.put("rerank-2.5", new Price(0.05, 0));
        p.put("rerank-3", new Price(0.05, 0));
        p.put("rerank-3-lite", new Price(0.02, 0));
        return p;
    }

    Quota quota(QuestionType type) {
        if (strictOnly && !type.answerable) {
            return new Quota(0, 0); // an unanswerable question has no source passage to find
        }
        return quotas.getOrDefault(type.letter, new Quota(0, 0));
    }

    /** The quotas of the pilot with N source passages: one question of each type a to e per passage, none of f, g, h. */
    static Map<String, Quota> pilotQuotas(int sourcePassages) {
        Map<String, Quota> q = new LinkedHashMap<>();
        for (String letter : new String[] {"a", "b", "c", "d", "e"}) {
            q.put(letter, new Quota(sourcePassages, Math.max(1, (int) Math.ceil(sourcePassages * 0.8))));
        }
        for (String letter : new String[] {"f", "g", "h"}) {
            q.put(letter, new Quota(0, 0));
        }
        return q;
    }

    java.nio.file.Path cacheDir(java.nio.file.Path out) {
        return cacheDirectory == null || cacheDirectory.isBlank() ? out.resolve("cache") : java.nio.file.Path.of(cacheDirectory);
    }

    Price price(String model) {
        return prices.getOrDefault(model, fallbackPrice);
    }

    boolean priced(String model) {
        return prices.containsKey(model);
    }

    static EvalConfig load(java.nio.file.Path file) throws java.io.IOException {
        EvalConfig config = new EvalConfig();
        if (file != null) {
            Json.MAPPER.readerForUpdating(config).readValue(java.nio.file.Files.readString(file));
        }
        return config;
    }
}
