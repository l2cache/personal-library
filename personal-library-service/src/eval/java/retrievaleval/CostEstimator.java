package retrievaleval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The dry run: how many calls and tokens each phase needs and what they cost at the prices of the configuration, with no
 * call to any vendor. The corpus is read from the database (the passages decide the size of the index phases); what
 * depends on earlier results (the pool of the judge, the regeneration of paraphrases) uses the assumptions of the
 * configuration. A phase that already has results in the cache is shown with them, and the remainder is what a run would
 * still pay.
 */
final class CostEstimator {

    /** One phase: planned calls and tokens, what the cache already holds, the model and the price. */
    record Row(String phase, String model, long calls, long inputTokens, long outputTokens, long cachedCalls, double usd,
            double usdRemaining) {
    }

    private final Corpus corpus;
    private final EvalConfig config;
    private final Path cacheRoot;
    private final PromptFiles prompts;

    CostEstimator(Corpus corpus, EvalConfig config, Path out) {
        this.corpus = corpus;
        this.config = config;
        this.cacheRoot = out.resolve("cache");
        this.prompts = new PromptFiles(out.resolve("prompts"));
    }

    List<Row> estimate() {
        prompts.install();
        List<Row> rows = new ArrayList<>();
        long n = corpus.passages.size();
        double avgPassageTokens = corpus.passages.stream().mapToInt(p -> p.text().length() / 4).average().orElse(200);
        double avgPrefixTokens = corpus.passages.stream().mapToInt(p -> p.prefix().length() / 4).average().orElse(20);

        long generated = 0;
        long regenerated = 0;
        double sourceTokens = 0;
        for (QuestionType t : QuestionType.values()) {
            double factor = t.answerable ? config.overgenerate : config.overgenerateUnanswerable;
            long count = (long) Math.ceil(config.quota(t).target * factor);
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
        long promptQ = tokens(prompts.text("eval/question"));
        rows.add(row("questions", config.questionModel, generated + regenerated, (long) ((promptQ + avgSourceTokens) * (generated + regenerated)),
                (long) config.questionOutputTokens * (generated + regenerated), config.questionVendor));
        long promptV = tokens(prompts.text("eval/validate-question"));
        rows.add(row("validate", config.validatorModel, generated, (long) ((promptV + avgSourceTokens + 40) * generated),
                (long) config.validateOutputTokens * generated, config.validatorVendor));

        rows.add(embedRow("v1.embed", n, (long) ((avgPassageTokens + avgPrefixTokens) * n)));
        long promptC = tokens(prompts.text("eval/context"));
        rows.add(row("v2.context", config.indexModel, n, (long) ((promptC + avgPassageTokens + 400) * n),
                (long) config.contextOutputTokens * n, config.indexVendor));
        rows.add(embedRow("v2.embed", n, (long) ((avgPassageTokens + avgPrefixTokens + 60) * n)));
        long promptD = tokens(prompts.text("eval/doc2query"));
        rows.add(row("v4.questions", config.indexModel, n, (long) ((promptD + avgPassageTokens) * n),
                (long) config.doc2queryOutputTokens * n, config.indexVendor));
        long vectors = n * (config.doc2queryMin + config.doc2queryMax) / 2;
        rows.add(embedRow("v4.embed", vectors, vectors * 25));
        rows.add(embedRow("query.embed", questions, questions * 20));

        long rerankPairs = questions * config.rerankCandidates * 5;
        double rerankTokens = rerankPairs * (avgPassageTokens + 20);
        rows.add(new Row("rerank (worst case: no pair shared between the 5 rerank variants)", config.rerankModel, rerankPairs,
                (long) rerankTokens, 0, count("rerank"), rerankTokens * config.price(config.rerankModel).input / 1e6,
                remaining(rerankTokens * config.price(config.rerankModel).input / 1e6, rerankPairs, count("rerank"))));

        long poolPairs = questions * config.expectedPoolSize;
        long judgeCalls = (long) Math.ceil(poolPairs / (double) config.judgeBatch);
        long promptJ = tokens(prompts.text("eval/judge"));
        rows.add(row("judge", config.judgeModel, judgeCalls, (long) (promptJ * judgeCalls + poolPairs * (avgPassageTokens + 30)),
                poolPairs * config.judgeOutputTokensPerPassage, config.judgeVendor));
        long pool2 = Math.round(poolPairs * config.judge2Fraction);
        long calls2 = (long) Math.ceil(pool2 / (double) config.judgeBatch);
        rows.add(row("judge2", config.judge2Model, calls2, (long) (promptJ * calls2 + pool2 * (avgPassageTokens + 30)),
                pool2 * config.judgeOutputTokensPerPassage, config.judge2Vendor));
        long decisions = questions * 3L * config.filterCandidates;
        double decisionUsd = decisions * config.decisionInputTokens * config.price("gpt-6-luna").input / 1e6;
        rows.add(new Row("filter (relevance decisions: production retriever, B0 port, best-variant port)", "gpt-6-luna", questions * 3,
                decisions * config.decisionInputTokens, 0, count("filter.production") + count("filter.port"), decisionUsd,
                remaining(decisionUsd, questions * 3, count("filter.production") + count("filter.port"))));
        return rows;
    }

    private Row embedRow(String phase, long texts, long tokens) {
        String model = corpus.model;
        double usd = tokens * config.price(model).input / 1e6;
        long cached = count(phase);
        return new Row(phase, corpus.vendor + "/" + model, texts, tokens, 0, cached, usd, remaining(usd, texts, cached));
    }

    private Row row(String phase, String model, long calls, long in, long out, String vendor) {
        EvalConfig.Price price = config.price(model);
        double usd = (in * price.input + out * price.output) / 1e6;
        long cached = count(phase);
        return new Row(phase, vendor + "/" + model, calls, in, out, cached, usd, remaining(usd, calls, cached));
    }

    private static double remaining(double usd, long calls, long cached) {
        return calls == 0 ? 0 : usd * Math.max(0, calls - cached) / calls;
    }

    private static long tokens(String text) {
        return text.length() / 4;
    }

    private long count(String phase) {
        Path dir = cacheRoot.resolve(phase);
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.toString().endsWith(".json")).count();
        } catch (IOException e) {
            return 0;
        }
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
        Report.table(md, new String[] {"Phase", "Model", "Calls", "Tokens in / out", "Already cached", "USD (all)", "USD (still to pay)"}, table);
        text.append(md);
        text.append("\nPrices (USD per million tokens, from the configuration; check them against the vendors' price pages):\n");
        config.prices.forEach((model, p) -> text.append(String.format(Locale.ROOT, "  %-20s in %.3f  out %.3f%n", model, p.input, p.output)));
        text.append("\nEstimates: tokens are characters / 4; the judge pool is assumed ").append(config.expectedPoolSize)
                .append(" passages per question, rerank pairs are the worst case; cached = result files already in the output directory.\n");
        for (String model : List.of(config.questionModel, config.indexModel, config.validatorModel, config.judgeModel, config.judge2Model, config.rerankModel, corpus.model)) {
            if (!config.priced(model)) {
                text.append("WARNING: no price for ").append(model).append(" in the table; the fallback price was used.\n");
            }
        }
        return text.toString();
    }
}
