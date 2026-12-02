package retrievaleval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.personallibrary.model.EmbeddingGateway;

import tools.jackson.databind.JsonNode;

/**
 * The dry run: how many calls and tokens each phase needs and what they cost at the prices of the configuration, with no
 * call to any vendor. The corpus is read from the database (the passages decide the size of the index phases); what
 * depends on earlier results (the pool of the judge, the regeneration of paraphrases) uses the assumptions of the
 * configuration. Tokens are estimated by {@link Tokens}, the estimate the spend cap and the report use too.
 *
 * <p>A result in the cache counts as already paid only when its key is the one a run would look up now: the index phases
 * derive their keys from the passages, the prompt files and the models, so a changed prompt, model or passage is not
 * counted. Phases whose inputs depend on earlier results (questions, validation, judging, rerank, the retriever, the
 * query embeddings) are shown as still to pay in full: their cached files cannot be matched without running them.
 */
final class CostEstimator {

    /** One phase: planned calls and tokens, the cached results that match the current inputs, the model and the price. */
    record Row(String phase, String model, long calls, long inputTokens, long outputTokens, long cachedCalls, double usd,
            double usdRemaining) {
    }

    private final Corpus corpus;
    private final EvalConfig config;
    private final FileCache cache;
    private final PromptFiles prompts;

    CostEstimator(Corpus corpus, EvalConfig config, java.nio.file.Path out) {
        this.corpus = corpus;
        this.config = config;
        this.cache = new FileCache(config.cacheDir(out));
        this.prompts = new PromptFiles(out.resolve("prompts"));
    }

    private boolean filter = true;
    /** USD of the R2 reranker calls when V3's pairs are already cached (see {@link #render}); 0 when R2 is not part of the run. */
    private double r2Bound;

    /** Whether the retriever with the relevance filter is part of the run ({@code --no-filter} leaves it out). */
    CostEstimator withFilter(boolean filter) {
        this.filter = filter;
        return this;
    }

    List<Row> estimate() {
        prompts.install();
        List<Row> rows = new ArrayList<>();
        long n = corpus.passages.size();
        double avgPassageTokens = corpus.passages.stream().mapToLong(p -> Tokens.estimate(p.text())).average().orElse(200);
        double avgPrefixTokens = corpus.passages.stream().mapToLong(p -> Tokens.estimate(p.prefix())).average().orElse(20);

        long generated = 0;
        long regenerated = 0;
        double sourceTokens = 0;
        int available = Sampler.order(corpus, config.seed).size();
        for (QuestionType t : QuestionType.values()) {
            long count = QuestionFactory.candidates(config, t, available);
            generated += count;
            if (t == QuestionType.PARAPHRASE) {
                regenerated += Math.round(count * config.regenerationRate);
            }
            double sources = switch (t) {
                case MULTI -> 2.5;
                case CROSS -> 2;
                default -> 1;
            };
            sourceTokens += count * sources * avgPassageTokens;
        }
        long questions = generated;
        double avgSourceTokens = sourceTokens / Math.max(1, generated);
        long promptQ = Tokens.estimate(prompts.text("eval/question"));
        rows.add(row("questions", config.questionModel, generated + regenerated, (long) ((promptQ + avgSourceTokens) * (generated + regenerated)),
                (long) config.questionOutputTokens * (generated + regenerated), config.questionVendor, 0));
        long promptV = Tokens.estimate(prompts.text("eval/validate-question"));
        rows.add(row("validate", config.validatorModel, generated, (long) ((promptV + avgSourceTokens + 40) * generated),
                (long) config.validateOutputTokens * generated, config.validatorVendor, 0));

        List<String> originals = corpus.passages.stream().map(Corpus.Passage::text).toList();
        rows.add(embedRow("v0.embed", n, (long) (avgPassageTokens * n), matchedEmbeddings("v0.embed", originals)));
        rows.add(embedRow("v1.embed", n, (long) ((avgPassageTokens + avgPrefixTokens) * n),
                matchedEmbeddings("v1.embed", corpus.passages.stream().map(IndexBuilder::v1Text).toList())));

        long promptC = Tokens.estimate(prompts.text("eval/context"));
        List<String> contexts = new ArrayList<>();
        long contextMatched = 0;
        for (Corpus.Passage p : corpus.passages) {
            String key = Llm.key(prompts, "eval/context", IndexBuilder.contextVariables(corpus, config, p), config.indexVendor, config.indexModel);
            Optional<FileCache.Entry> hit = cache.get("v2.context", key);
            contextMatched += hit.isPresent() ? 1 : 0;
            contexts.add(hit.map(e -> Json.tree(e.output()).get("context").asString().strip()).orElse(null));
        }
        rows.add(row("v2.context", config.indexModel, n, (long) ((promptC + avgPassageTokens + 400) * n),
                (long) config.contextOutputTokens * n, config.indexVendor, contextMatched));
        long v2Matched = 0;
        for (int i = 0; i < corpus.passages.size(); i++) {
            // the text a run embeds depends on the context; without a cached context the key cannot be known
            if (contexts.get(i) != null && !contexts.get(i).isEmpty() && cache.has("v2.embed",
                    Embedder.key(corpus.vendor, corpus.model, EmbeddingGateway.Purpose.DOCUMENT, IndexBuilder.v2Text(corpus.passages.get(i), contexts.get(i))))) {
                v2Matched++;
            }
        }
        rows.add(embedRow("v2.embed", n, (long) ((avgPassageTokens + avgPrefixTokens + 60) * n), v2Matched));

        long promptD = Tokens.estimate(prompts.text("eval/doc2query"));
        long questionMatched = 0;
        long knownQuestionsEmbedded = 0;
        for (Corpus.Passage p : corpus.passages) {
            String key = Llm.key(prompts, "eval/doc2query", IndexBuilder.questionVariables(config, p), config.indexVendor, config.indexModel);
            Optional<FileCache.Entry> hit = cache.get("v4.questions", key);
            if (hit.isPresent()) {
                questionMatched++;
                java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
                for (JsonNode q : Json.tree(hit.get().output()).get("questions")) {
                    String text = q.asString().strip();
                    if (!text.isEmpty() && unique.size() < config.doc2queryMax) {
                        unique.add(text);
                    }
                }
                for (String q : unique) {
                    knownQuestionsEmbedded += cache.has("v4.embed", Embedder.key(corpus.vendor, corpus.model, EmbeddingGateway.Purpose.DOCUMENT, q)) ? 1 : 0;
                }
            }
        }
        rows.add(row("v4.questions", config.indexModel, n, (long) ((promptD + avgPassageTokens) * n),
                (long) config.doc2queryOutputTokens * n, config.indexVendor, questionMatched));
        long vectors = n * (config.doc2queryMin + config.doc2queryMax) / 2;
        rows.add(embedRow("v4.embed", vectors, vectors * 25, Math.min(vectors, knownQuestionsEmbedded)));
        rows.add(embedRow("query.embed", questions, questions * 20, 0));

        List<String> selected = Variants.select(config, List.of());
        long basicReranked = Variants.BASIC_RERANKED.stream().filter(selected::contains).count();
        long r2Reranked = Variants.r2New(config).stream().filter(v -> v.endsWith(Variants.RERANKED)).filter(selected::contains).count();
        double perPairUsd = (avgPassageTokens + 20) * config.price(config.rerankModel).input / 1e6;
        if (basicReranked > 0) {
            long pairs = questions * config.rerankCandidates * basicReranked;
            rows.add(new Row("rerank (worst case: no pair shared between the " + basicReranked + " rerank variants)", config.rerankModel,
                    pairs, (long) (pairs * (avgPassageTokens + 20)), 0, 0, pairs * perPairUsd, pairs * perPairUsd));
        }
        if (r2Reranked > 0) {
            long pairs = questions * config.rerankCandidates * r2Reranked;
            rows.add(new Row("rerank R2 (worst case: no pair shared between the " + r2Reranked + " reranked R2 variants or with V3)",
                    config.rerankModel, pairs, (long) (pairs * (avgPassageTokens + 20)), 0, 0, pairs * perPairUsd, pairs * perPairUsd));
            r2Bound = questions * config.rerankCandidates * perPairUsd;
        }

        if (!config.strictOnly) {
            judgeRows(rows, questions, avgPassageTokens);
        }
        if (filter) {
            long decisions = questions * 3L * config.filterCandidates;
            long decisionTokens = Math.round(decisions * Filtering.assumedTokensPerDecision(corpus, config));
            double decisionUsd = decisionTokens * config.price("gpt-6-luna").input / 1e6;
            rows.add(new Row("filter (relevance decisions: production retriever, B0 port, best-variant port)", "gpt-6-luna", questions * 3,
                    decisionTokens, 0, 0, decisionUsd, decisionUsd));
        }
        return rows;
    }

    private void judgeRows(List<Row> rows, long questions, double avgPassageTokens) {
        long poolPairs = questions * config.expectedPoolSize;
        long judgeCalls = (long) Math.ceil(poolPairs / (double) config.judgeBatch);
        long promptJ = Tokens.estimate(prompts.text("eval/judge"));
        rows.add(row("judge", config.judgeModel, judgeCalls, (long) (promptJ * judgeCalls + poolPairs * (avgPassageTokens + 30)),
                poolPairs * config.judgeOutputTokensPerPassage, config.judgeVendor, 0));
        long pool2 = Math.round(poolPairs * config.judge2Fraction);
        long calls2 = (long) Math.ceil(pool2 / (double) config.judgeBatch);
        rows.add(row("judge2", config.judge2Model, calls2, (long) (promptJ * calls2 + pool2 * (avgPassageTokens + 30)),
                pool2 * config.judgeOutputTokensPerPassage, config.judge2Vendor, 0));
    }

    private long matchedEmbeddings(String phase, List<String> texts) {
        long matched = 0;
        for (String text : texts) {
            matched += cache.has(phase, Embedder.key(corpus.vendor, corpus.model, EmbeddingGateway.Purpose.DOCUMENT, text)) ? 1 : 0;
        }
        return matched;
    }

    private Row embedRow(String phase, long texts, long tokens, long matched) {
        String model = corpus.model;
        double usd = tokens * config.price(model).input / 1e6;
        return new Row(phase, corpus.vendor + "/" + model, texts, tokens, 0, matched, usd, remaining(usd, texts, matched));
    }

    private Row row(String phase, String model, long calls, long in, long out, String vendor, long matched) {
        EvalConfig.Price price = config.price(model);
        double usd = (in * price.input + out * price.output) / 1e6;
        return new Row(phase, vendor + "/" + model, calls, in, out, matched, usd, remaining(usd, calls, matched));
    }

    private static double remaining(double usd, long calls, long matched) {
        return calls == 0 ? 0 : usd * Math.max(0, calls - matched) / calls;
    }

    String render(List<Row> rows) {
        StringBuilder text = new StringBuilder("Dry run: no call was made to any vendor.\n\n");
        List<String[]> table = new ArrayList<>();
        double total = 0;
        double remaining = 0;
        for (Row r : rows) {
            table.add(new String[] {r.phase(), r.model(), "" + r.calls(), r.inputTokens() + " / " + r.outputTokens(), "" + r.cachedCalls(),
                    String.format(Locale.ROOT, "$%.2f", r.usd()), String.format(Locale.ROOT, "$%.2f", r.usdRemaining())});
            total += r.usd();
            remaining += r.usdRemaining();
        }
        table.add(new String[] {"TOTAL", "", "", "", "", String.format(Locale.ROOT, "$%.2f", total), String.format(Locale.ROOT, "$%.2f", remaining)});
        StringBuilder md = new StringBuilder();
        Report.table(md, new String[] {"Phase", "Model", "Calls", "Tokens in / out", "Cached and matching", "USD (all)", "USD (still to pay)"}, table);
        text.append(md);
        text.append("\nPrices (USD per million tokens, from the configuration; check them against the vendors' price pages):\n");
        config.prices.forEach((model, p) -> text.append(String.format(Locale.ROOT, "  %-20s in %.3f  out %.3f%n", model, p.input, p.output)));
        text.append("\nEstimates: tokens are characters / 3 (characters / 2 for text that is mostly not in the Latin script), the estimate the spend cap and the report use too; ")
                .append("the judge pool is assumed ").append(config.expectedPoolSize).append(" passages per question; rerank pairs are the worst case; ")
                .append("a relevance decision is assumed ").append(Math.round(Filtering.assumedTokensPerDecision(corpus, config))).append(" input tokens per passage (the run measures it).\n")
                .append("A cached result counts as paid only when its key matches what a run would look up now (same passage text, prompt file, model); ")
                .append("questions, validation, judging, rerank, the retriever and the query embeddings depend on earlier results and show 0 until they are run again.\n");
        if (r2Bound > 0) {
            text.append(String.format(Locale.ROOT, "R2 rerank, tighter bound: every R2 list is drawn from the first %d passages of each leg, so when the pairs of V3 "
                    + "(production's candidates) are already in the cache at most %d pairs per question are new: at most $%.2f in all.%n",
                    config.candidates, config.candidates, r2Bound));
        }
        if (config.strictOnly) {
            text.append("STRICT-ONLY mode is on: ").append(Report.STRICT_ONLY_LEFT_OUT).append(" Their phases (judge, judge2) are not in the table")
                    .append(" and no unanswerable question (h) is generated.\n");
        }
        if (config.sourcePassages > 0) {
            text.append("SOURCE PASSAGES: the questions of every type are written from the first ")
                    .append(QuestionFactory.sourcePassageCount(config, Sampler.order(corpus, config.seed).size()))
                    .append(" passages of the stratified order (candidates per type: a ")
                    .append(QuestionFactory.candidates(config, QuestionType.FACTUAL, Sampler.order(corpus, config.seed).size()))
                    .append("); the library that is indexed and searched stays whole (").append(corpus.passages.size()).append(" passages).\n");
        }
        if (!filter) {
            text.append("--no-filter: the retriever with the relevance filter is not part of the run and not in the table.\n");
        }
        if (config.cacheDirectory != null) {
            text.append("Cache: ").append(config.cacheDirectory).append(" (index results found there are counted as already paid when their key matches).\n");
        }
        if (!corpus.restriction.isEmpty()) {
            text.append("Restricted: ").append(corpus.restriction).append(" (").append(corpus.passages.size()).append(" passages).\n");
        }
        for (String model : List.of(config.questionModel, config.indexModel, config.validatorModel, config.judgeModel, config.judge2Model, config.rerankModel, corpus.model)) {
            if (!config.priced(model)) {
                text.append("WARNING: no price for ").append(model).append(" in the table; the fallback price was used.\n");
            }
        }
        return text.toString();
    }
}
