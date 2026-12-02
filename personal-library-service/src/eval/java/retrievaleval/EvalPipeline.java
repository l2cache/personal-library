package retrievaleval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;

/**
 * The whole evaluation, phase by phase: the test set (generate, check overlap, validate, quotas), the index artefacts of
 * the variants, the query vectors, the ranked lists of every variant, the end-to-end retriever with the relevance filter,
 * pooling and judging, the second judge, the statistics and the report. Every model result is cached under the output
 * directory, so a run that stops (crash, spend cap) continues where it stopped and a second run pays nothing.
 */
final class EvalPipeline {

    /**
     * @param maxSpendUsd   0 or less: no cap
     * @param extras        variants added to the built-in ones (the tests plant an oracle and a random ranking)
     * @param filter        also measure the end-to-end retriever with the relevance filter
     * @param selection     the books the evaluation is restricted to (all of them by default)
     */
    record Options(Path out, EvalConfig config, double maxSpendUsd, Rerank.Backend rerankBackend,
            Map<String, Variants.Extra> extras, boolean filter, CorpusLoader.Selection selection) {

        Options(Path out, EvalConfig config, double maxSpendUsd, Rerank.Backend rerankBackend, Map<String, Variants.Extra> extras,
                boolean filter) {
            this(out, config, maxSpendUsd, rerankBackend, extras, filter, CorpusLoader.Selection.ALL);
        }
    }

    private final Services services;
    private final Options options;

    EvalPipeline(Services services, Options options) {
        this.services = services;
        this.options = options;
    }

    RunData run() {
        EvalConfig config = options.config();
        Path out = options.out();
        try {
            Files.createDirectories(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        RunData data = new RunData();
        data.config = config;
        data.editedPrompts = prompts.install();
        FileCache cache = new FileCache(config.cacheDir(out));
        Ledger ledger = new Ledger();
        Budget budget = new Budget(options.maxSpendUsd());
        data.ledger = ledger;
        EmbeddingSpace space = services.spaces().active();
        CorpusLoader.Selection selection = options.selection();
        Corpus corpus = new CorpusLoader(services.jdbc()).load(space, new CorpusLoader.Selection(selection.books(),
                selection.maxPassages(), config.seed));
        data.corpus = corpus;
        if (!corpus.restriction.isEmpty()) {
            data.warnings.add("RESTRICTED to " + corpus.restrictedBooks.size() + " book(s) (" + corpus.restriction
                    + "): passages are indexed and used as sources only there, and B0 searches the same books through production's book scope");
        }
        if (corpus.passages.isEmpty()) {
            throw new IllegalStateException("The library has no retrievable passages in the active embedding space " + space.key());
        }
        if (corpus.books().size() < 2) {
            data.warnings.add("The library has fewer than two books: cross-book questions (g) cannot be built");
        }
        for (String name : PromptFiles.FILES) {
            if (name.endsWith(".md")) {
                data.promptHashes.put(name, prompts.sha(name.substring(0, name.length() - 3)));
            }
        }
        Llm llm = new Llm(services.generation(), prompts, cache, ledger, budget, config, services.stubProfile());
        Embedder embedder = new Embedder(services.embeddings(), cache, ledger, budget, config, space.vendor(), space.model(), services.stubProfile());
        Rerank rerank = new Rerank(options.rerankBackend(), cache, ledger, budget, config, config.rerankModel);
        EvalIndex index = new EvalIndex(services.jdbc());
        UsageAudit audit = new UsageAudit(services.jdbc(), config, ledger, budget);
        audit.begin();
        data.audit = audit;
        IndexBuilder.Summary built = null;
        try {
            QuestionFactory factory = new QuestionFactory(corpus, llm, config);
            QuestionFactory.Result testSet = factory.build();
            data.reports.putAll(testSet.reports());
            data.questions = new ArrayList<>(testSet.questions());
            data.candidates = testSet.all();
            data.sourcePassages = new ArrayList<>(factory.sourcePassages());
            write(out.resolve("questions.json"), Json.pretty(Map.of("questions", testSet.questions(),
                    "reports", testSet.reports().values().stream().map(Report.TypeRow::of).toList(),
                    "candidates", testSet.all().stream().map(Report.CandidateRow::of).toList())));

            audit.reconcile();

            built = new IndexBuilder(corpus, llm, embedder, index, config).build();
            data.warnings.addAll(built.warnings());
            data.v0MeanCosine = built.v0MeanCosine();
            data.v0MinCosine = built.v0MinCosine();
            data.failures.add(new Failures.Count("contexts (V2)", built.contextsMissing(), built.passages()));
            data.failures.add(new Failures.Count("doc2query outputs (V4)", built.questionsMissing(), built.passages()));
            audit.reconcile();
            Failures.abortIfNeeded(data.failures, config);

            List<float[]> queryVectors = embedder.embed("query.embed", data.questions.stream().map(Question::text).toList(),
                    EmbeddingGateway.Purpose.QUERY);
            Variants variants = new Variants(services.search(), index, corpus, config, new Rerank(options.rerankBackend(),
                    cache, ledger, budget, config, config.rerankModel));
            options.extras().forEach(variants::withExtra);

            Map<String, float[]> vectors = new LinkedHashMap<>();
            for (int i = 0; i < data.questions.size(); i++) {
                vectors.put(data.questions.get(i).id(), queryVectors.get(i));
            }
            retrieve(data, variants, queryVectors);
            audit.reconcile();
            split(data);
            if (options.filter()) {
                filter(data, cache, ledger, budget, audit);
            }
            if (!config.strictOnly) {
                judge(data, llm);
            }
            audit.reconcile();
            timeVariants(data, variants, vectors);
        } catch (SpendCapReached stop) {
            data.status = "STOPPED_AT_SPEND_CAP";
            data.warnings.add(stop.getMessage());
            data.spent = budget.spent();
            Report.writePartial(out, data, built, config);
            return data;
        } catch (Failures.RunAborted aborted) {
            data.status = "ABORTED_TOO_MANY_FAILURES";
            data.warnings.add(aborted.getMessage());
            data.spent = budget.spent();
            Report.writePartial(out, data, built, config);
            return data;
        }
        data.spent = budget.spent();
        for (Question.TypeReport r : data.reports.values()) {
            if (r.delivered() < r.target()) {
                data.warnings.add("SHORTFALL type " + r.type().letter + " (" + r.type().title + "): delivered " + r.delivered()
                        + " of the target " + r.target() + " (minimum " + r.minimum() + ", " + r.status() + ")");
            }
        }
        boolean degraded = Failures.worst(data.failures, config) != Failures.Level.OK;
        for (Failures.Count c : data.failures) {
            if (Failures.level(c, config) != Failures.Level.OK) {
                data.warnings.add("DEGRADED: " + c.failed() + " of " + c.total() + " " + c.what() + " failed ("
                        + String.format(java.util.Locale.ROOT, "%.1f%%", c.share() * 100) + ", more than "
                        + String.format(java.util.Locale.ROOT, "%.0f%%", config.degradedShare * 100) + "); results that depend on them are weaker");
            }
        }
        data.status = Failures.statusOf(data.reports.values().stream().anyMatch(r -> r.delivered() < r.minimum()),
                data.reports.values().stream().anyMatch(r -> r.delivered() < r.target()), degraded);
        Report.write(out, data, built, config);
        return data;
    }

    // ----- retrieval

    private void retrieve(RunData data, Variants variants, List<float[]> queryVectors) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < data.questions.size(); i++) {
            order.add(i);
        }
        List<Map<String, Variants.Result>> results = Par.map(order, data.config.concurrency, i -> {
            Question q = data.questions.get(i);
            return variants.runAll(q.id(), q.text(), queryVectors.get(i));
        });
        for (String name : variants.names()) {
            data.lists.put(name, new LinkedHashMap<>());
        }
        for (int i = 0; i < data.questions.size(); i++) {
            String id = data.questions.get(i).id();
            results.get(i).forEach((name, result) -> data.lists.get(name).put(id, result.ranked()));
        }
        int identical = 0;
        int vectorLegs = 0;
        int textLegs = 0;
        int unions = 0;
        for (int i = 0; i < data.questions.size(); i++) {
            Question q = data.questions.get(i);
            if (ids(data.lists.get(Variants.CONTROL).get(q.id())).equals(ids(data.lists.get(Variants.B0_RRF).get(q.id())))) {
                identical++;
            }
            if (ids(data.lists.get(Variants.UNION).get(q.id())).equals(ids(data.lists.get(Variants.B0).get(q.id())))) {
                unions++;
            }
            List<List<Fusion.Ranked>> own = variants.ownLegs(q.text(), queryVectors.get(i));
            if (sameScores(own.get(0), data.lists.get(Variants.B0_VECTOR).get(q.id()))) {
                vectorLegs++;
            }
            if (ids(own.get(1)).equals(ids(data.lists.get(Variants.B0_TEXT).get(q.id())))) {
                textLegs++;
            }
        }
        double n = data.questions.size();
        data.parityVector = vectorLegs / n;
        data.parityText = textLegs / n;
        data.parityControl = identical / n;
        data.parityUnion = unions / n;
        data.fidelity.put("Vector leg: the harness's own exact scan has the same cosine scores in the same order as production's, share of "
                + "questions (equal scores may swap places: production leaves their order to the planner)", vectorLegs / n);
        data.fidelity.put("Text leg: the harness's own full-text leg returns production's passages in production's order, share of questions",
                textLegs / n);
        data.fidelity.put("CTRL (the harness's own hybrid over the original text and vectors) returns B0.rrf's top-"
                + data.config.candidates + " in the same order, share of questions (lower than the two legs only through equal scores)",
                identical / n);
        data.fidelity.put("R2.union (the harness's own candidate pool: the first " + data.config.unionVectorK + " of the exact vector order and the first "
                + data.config.unionTextK + " of its full-text leg, by cosine) returns B0's pool (production's hybrid search) in the same order, share of questions",
                unions / n);
    }

    /** Equal cosine scores place by place: the same ranking up to the order of exactly tied passages. */
    private static boolean sameScores(List<Fusion.Ranked> a, List<Fusion.Ranked> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (Math.abs(a.get(i).score() - b.get(i).score()) > 1e-6) {
                return false;
            }
        }
        return true;
    }

    private static List<UUID> ids(List<Fusion.Ranked> list) {
        return list.stream().map(Fusion.Ranked::chunkId).toList();
    }

    // ----- the end-to-end retriever

    /**
     * The answerable questions in two seeded halves: the variant that gets the retriever measured is chosen on the first,
     * and the comparison of that choice with the baseline is made on the second, which played no part in the choice.
     */
    static void split(RunData data) {
        List<Question> answerable = new ArrayList<>(data.questions.stream().filter(q -> q.type().answerable).toList());
        answerable.sort(java.util.Comparator.comparing(Question::id));
        java.util.Collections.shuffle(answerable, new java.util.Random(data.config.seed ^ 0x4E1DL));
        int half = answerable.size() / 2;
        data.selectionHalf.clear();
        data.measurementHalf.clear();
        for (int i = 0; i < answerable.size(); i++) {
            (i < half ? data.selectionHalf : data.measurementHalf).add(answerable.get(i).id());
        }
    }

    private void filter(RunData data, FileCache cache, Ledger ledger, Budget budget, UsageAudit audit) {
        Corpus corpus = data.corpus;
        Filtering filtering = new Filtering(services.retriever(), services.resolver(), services.classification(),
                services.promptRepository(), corpus, cache, ledger, budget, data.config);
        String best = bestVariant(data);
        List<Question> questions = data.questions;
        List<List<Fusion.Ranked>> production = Par.map(questions, data.config.concurrency, q -> filtering.production(q.text()));
        Map<String, UsageAudit.Measured> measuredRetriever = audit.reconcile();
        UsageAudit.Measured retrieverUsage = measuredRetriever.get(UsageAudit.RETRIEVER_PHASE);
        if (retrieverUsage != null) {
            filtering.restate(UsageAudit.RETRIEVER_PHASE, retrieverUsage.usd(), retrieverUsage.inputTokens());
        }
        List<List<Fusion.Ranked>> port = Par.map(questions, data.config.concurrency,
                q -> filtering.port(q.text(), data.lists.get(Variants.B0).get(q.id()), Variants.evidenceFloor(Variants.B0)));
        data.lists.put("B0+F", new LinkedHashMap<>());
        data.lists.put("B0+F(port)", new LinkedHashMap<>());
        for (int i = 0; i < questions.size(); i++) {
            data.lists.get("B0+F").put(questions.get(i).id(), production.get(i));
            data.lists.get("B0+F(port)").put(questions.get(i).id(), port.get(i));
        }
        data.fidelity.put("B0+F(port) returns the same passages as the production retriever, share of questions",
                Filtering.agreement(production.stream().map(EvalPipeline::ids).toList(), port.stream().map(EvalPipeline::ids).toList()));
        data.variantOfFilter = best;
        if (!best.equals(Variants.B0)) {
            List<List<Fusion.Ranked>> bestPort = Par.map(questions, data.config.concurrency,
                    q -> filtering.port(q.text(), data.lists.get(best).get(q.id()), Variants.evidenceFloor(best)));
            String name = best + "+F(port)";
            data.lists.put(name, new LinkedHashMap<>());
            for (int i = 0; i < questions.size(); i++) {
                data.lists.get(name).put(questions.get(i).id(), bestPort.get(i));
            }
        }
    }

    /**
     * The variant that gets the retriever measured next to the baseline: the best by the strict measures (source
     * passages, no judge needed: the choice cannot depend on the judgments that come after it), Recall@10 first, then MRR@10,
     * over the selection half of the questions only (the other half is where the choice is measured).
     */
    static String bestVariant(RunData data) {
        String best = Variants.B0;
        boolean split = !data.selectionHalf.isEmpty();
        double bestRecall = -1;
        double bestMrr = -1;
        for (String variant : data.lists.keySet()) {
            if (Variants.DIAGNOSTIC.contains(variant) || variant.contains("+F")) {
                continue;
            }
            double recall = 0;
            double mrr = 0;
            int n = 0;
            for (Question q : data.questions) {
                if (!q.type().answerable || (split && !data.selectionHalf.contains(q.id()))) {
                    continue;
                }
                List<UUID> ranked = ids(data.lists.get(variant).get(q.id()));
                Set<UUID> sources = Set.copyOf(q.sources());
                recall += Metrics.recallAtK(ranked, sources, 10);
                mrr += Metrics.reciprocalRankAtK(ranked, sources, 10);
                n++;
            }
            if (n == 0) {
                continue;
            }
            recall /= n;
            mrr /= n;
            if (recall > bestRecall + 1e-12 || (Math.abs(recall - bestRecall) <= 1e-12 && mrr > bestMrr)) {
                best = variant;
                bestRecall = recall;
                bestMrr = mrr;
            }
        }
        return best;
    }

    // ----- judging

    private void judge(RunData data, Llm llm) {
        EvalConfig config = data.config;
        Judging judging = new Judging(data.corpus, llm, config);
        List<Question> all = data.questions;
        Map<String, Set<UUID>> pools = new LinkedHashMap<>();
        for (Question q : all) {
            pools.put(q.id(), Judging.pool(q, data.listsOf(q.id()), config.poolDepth));
        }
        List<Map<UUID, Judging.Judgment>> graded = Par.map(all, config.concurrency,
                q -> judging.judge("judge", config.judgeVendor, config.judgeModel, q, pools.get(q.id())));
        for (int i = 0; i < all.size(); i++) {
            data.judgments.put(all.get(i).id(), graded.get(i));
        }

        // an unanswerable question that the pool turned out to answer is not unanswerable: leave it out and say so
        List<Question> kept = new ArrayList<>();
        Question.TypeReport report = data.reports.get(QuestionType.UNANSWERABLE);
        Map<String, Integer> dropped = new LinkedHashMap<>(report.dropped());
        int target = report.target();
        int keptUnanswerable = 0;
        int answerableAfterJudging = 0;
        int overQuota = 0;
        for (Question q : all) {
            if (q.type().answerable) {
                kept.add(q);
                continue;
            }
            Map<UUID, Judging.Judgment> j = data.judgments.get(q.id());
            UUID answer = j.entrySet().stream().filter(e -> e.getValue().grade() == 2).map(Map.Entry::getKey).findFirst().orElse(null);
            if (answer != null) {
                answerableAfterJudging++;
                data.answerableAfterAll.add(q.id() + " \"" + q.text() + "\" is answered by passage " + answer);
            } else if (keptUnanswerable < target) {
                kept.add(q);
                keptUnanswerable++;
            } else {
                overQuota++;
            }
        }
        if (answerableAfterJudging > 0) {
            dropped.put("ANSWERED_BY_A_POOLED_PASSAGE", answerableAfterJudging);
        }
        if (overQuota > 0) {
            dropped.merge("OVER_QUOTA", overQuota, Integer::sum);
        }
        data.reports.put(QuestionType.UNANSWERABLE, new Question.TypeReport(QuestionType.UNANSWERABLE, report.target(),
                report.minimum(), report.candidates(), dropped, report.validated(), keptUnanswerable));
        data.questions = kept;

        List<Question> sample = Judging.secondJudgeSample(kept, config.judge2Fraction, config.seed);
        List<Map<UUID, Judging.Judgment>> second = Par.map(sample, config.concurrency,
                q -> judging.judge("judge2", config.judge2Vendor, config.judge2Model, q, pools.get(q.id())));
        for (int i = 0; i < sample.size(); i++) {
            data.judgments2.put(sample.get(i).id(), second.get(i));
        }
        long failed = 0;
        long total = 0;
        for (Map<String, Map<UUID, Judging.Judgment>> all2 : List.of(data.judgments, data.judgments2)) {
            for (Map<UUID, Judging.Judgment> m : all2.values()) {
                for (Judging.Judgment j : m.values()) {
                    total++;
                    failed += j.grade() < 0 ? 1 : 0;
                }
            }
        }
        data.failures.add(new Failures.Count("judgments", failed, total));
        Failures.abortIfNeeded(data.failures, config);
    }

    // ----- latency

    /** The first questions timed one at a time: latency of a variant is not measured with other queries in flight. */
    private void timeVariants(RunData data, Variants variants, Map<String, float[]> vectors) {
        int n = Math.min(data.config.latencyQuestions, data.questions.size());
        for (String name : variants.names()) {
            data.millis.put(name, new LinkedHashMap<>());
            data.rerankMillis.put(name, new LinkedHashMap<>());
        }
        for (int i = 0; i < n; i++) {
            Question q = data.questions.get(i);
            Map<String, Variants.Result> results = variants.runAll(q.id(), q.text(), vectors.get(q.id()));
            results.forEach((name, r) -> {
                data.millis.get(name).put(q.id(), r.millis());
                data.rerankMillis.get(name).put(q.id(), r.rerankMillis());
            });
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
