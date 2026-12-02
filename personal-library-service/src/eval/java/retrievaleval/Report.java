package retrievaleval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static retrievaleval.Evaluation.Metric;

/** Writes {@code report.md}, {@code results.json} and {@code spotcheck.md} from the data of a run. */
final class Report {

    record TypeRow(String type, String title, int target, int minimum, int candidates, Map<String, Integer> dropped,
            int validated, int delivered, String status) {
        static TypeRow of(Question.TypeReport r) {
            return new TypeRow(r.type().letter, r.type().title, r.target(), r.minimum(), r.candidates(), r.dropped(),
                    r.validated(), r.delivered(), r.status());
        }
    }

    record CandidateRow(String id, String type, String text, double overlap, int attempts, String dropped) {
        static CandidateRow of(QuestionFactory.Candidate c) {
            return new CandidateRow(c.id(), c.type().letter, c.text(), c.overlap(), c.attempts(), c.dropped());
        }
    }

    /** What strict-only mode leaves out, for the report and the dry run. */
    static final String STRICT_ONLY_LEFT_OUT = "the judge and the second judge, every measure that needs a judgment (pooled recall, pooled MRR and hit, nDCG, "
            + "the judged shares, Cohen's kappa), the spot-check sheet and the AUC of unanswerable questions (type h is not generated). "
            + "Only the strict measures are reported: whether a variant retrieves the source passage of the question.";

    private Report() {
    }

    private static String shortTitle(Metric m) {
        return m == Metric.NDCG10 ? "nDCG@10" : m.title;
    }

    private static String[] titles(String first, Metric[] metrics) {
        String[] titles = new String[metrics.length + 1];
        titles[0] = first;
        for (int i = 0; i < metrics.length; i++) {
            titles[i + 1] = shortTitle(metrics[i]);
        }
        return titles;
    }

    static void write(Path out, RunData data, IndexBuilder.Summary built, EvalConfig config) {
        Evaluation eval = new Evaluation(data);
        StringBuilder md = new StringBuilder();
        header(md, data, config);
        testSet(md, data, eval);
        sourcePassages(md, data);
        if (!config.strictOnly) {
            judgments(md, data, eval);
        }
        results(md, data, eval);
        if (!config.strictOnly) {
            unanswerable(md, data, eval);
        }
        latency(md, data, eval);
        indexCost(md, data, built, config);
        spend(md, data);
        checks(md, data, eval);
        write(out.resolve("report.md"), md.toString());
        write(out.resolve("results.json"), ResultsJson.build(data, eval, built));
        if (!config.strictOnly) {
            write(out.resolve("spotcheck.md"), spotCheck(data, config));
        }
    }

    /** A run that stopped before the statistics: what was spent, what the test set looked like, why it stopped. */
    static void writePartial(Path out, RunData data, IndexBuilder.Summary built, EvalConfig config) {
        StringBuilder md = new StringBuilder();
        header(md, data, config);
        md.append("\n**The run stopped before the statistics; no results are reported.** Run it again: everything paid for is cached.\n\n");
        md.append("## Test set so far\n\n");
        if (!data.reports.isEmpty()) {
            List<String[]> rows = new ArrayList<>();
            for (Question.TypeReport r : data.reports.values()) {
                rows.add(new String[] {r.type().letter + " " + r.type().title, "" + r.target(), "" + r.candidates(), "" + r.delivered(), r.status()});
            }
            table(md, new String[] {"Type", "Target", "Candidates", "Delivered", "Status"}, rows);
        }
        spend(md, data);
        write(out.resolve("report.md"), md.toString());
    }

    // ----- sections

    private static void header(StringBuilder md, RunData data, EvalConfig config) {
        md.append("# Retrieval evaluation report\n\n");
        md.append("**Status: ").append(data.status).append("**\n\n");
        if (config.strictOnly) {
            md.append("**STRICT-ONLY mode.** Left out: ").append(STRICT_ONLY_LEFT_OUT).append("\n\n");
        }
        if (config.sourcePassages > 0) {
            md.append("**Source passages: ").append(data.sourcePassages.size()).append(".** The questions of every type were written from the first ")
                    .append(data.sourcePassages.size()).append(" passages of the stratified order (seed ").append(config.seed)
                    .append("); the library that is indexed and searched is the whole library, not these passages. Questions that share a source passage are not independent.\n\n");
        }
        failures(md, data, config);
        parity(md, data);
        for (String w : data.warnings) {
            md.append("- WARNING: ").append(w).append('\n');
        }
        md.append('\n');
        md.append("- Library: ").append(data.corpus.passages.size()).append(" retrievable passages in ")
                .append(data.corpus.books().size()).append(" books; embedding space `").append(data.corpus.spaceKey)
                .append("` (").append(data.corpus.dimensions).append(" dimensions).\n");
        md.append("- Seed ").append(config.seed).append("; bootstrap resamples ").append(config.bootstrapResamples)
                .append(", permutations ").append(config.permutations).append(", confidence ").append((int) (config.confidence * 100)).append("%.\n");
        md.append("- Test questions by `").append(config.questionVendor).append('/').append(config.questionModel)
                .append("`; validation by `").append(config.validatorVendor).append('/').append(config.validatorModel)
                .append(config.strictOnly ? "`; no judge (strict-only)" : "`; judge `" + config.judgeVendor + '/' + config.judgeModel + "`, second judge `"
                        + config.judge2Vendor + '/' + config.judge2Model)
                .append("`; index text (V2 context, V4 questions) by `")
                .append(config.indexVendor).append('/').append(config.indexModel).append("`; reranker `").append(config.rerankModel).append("`.\n");
        md.append("- Prompt files (sha-256, first 12): ");
        data.promptHashes.forEach((k, v) -> md.append('`').append(k).append("` ").append(v, 0, 12).append("; "));
        md.append('\n');
        if (!data.editedPrompts.isEmpty()) {
            md.append("- Prompt files edited by hand since they were installed: ").append(String.join(", ", data.editedPrompts)).append('\n');
        }
        for (String model : config.strictOnly
                ? List.of(config.questionModel, config.indexModel, config.validatorModel, config.rerankModel, data.corpus.model)
                : List.of(config.questionModel, config.indexModel, config.validatorModel, config.judgeModel, config.judge2Model,
                        config.rerankModel, data.corpus.model)) {
            if (!config.priced(model)) {
                md.append("- WARNING: no price for `").append(model).append("` in the price table; the fallback price was used.\n");
            }
        }
        md.append('\n');
    }

    /** Failed model outputs, always at the top: a failure is never a silent grade or an empty text. */
    static void failures(StringBuilder md, RunData data, EvalConfig config) {
        if (data.failures.isEmpty()) {
            return;
        }
        md.append("**Failed model outputs:** ");
        List<String> parts = new ArrayList<>();
        for (Failures.Count c : data.failures) {
            Failures.Level level = Failures.level(c, config);
            parts.add(c.what() + " " + c.failed() + " of " + c.total() + " (" + pct(c.share()) + ")"
                    + (level == Failures.Level.OK ? "" : level == Failures.Level.DEGRADED ? " **DEGRADED**" : " **ABORT**"));
        }
        md.append(String.join("; ", parts)).append(".\n\n");
        md.append(config.strictOnly ? "A passage " : "A judgment that could not be graded after three tries is never counted as grade 0 or as not relevant: it is removed from the lists of every variant before the pooled measures and nDCG are computed, and an unanswerable question whose pool holds one is left out of the AUC (strict measures need no judgment); a passage ")
                .append("without a context is indexed without one and a passage without generated questions has none. Above ")
                .append((int) (config.degradedShare * 100)).append("% of a kind the run is COMPLETE_DEGRADED, above ")
                .append((int) (config.abortShare * 100)).append("% it stops.\n\n");
    }

    /** How far the harness's own legs are from production's, and the effect of re-embedding. */
    static void parity(StringBuilder md, RunData data) {
        if (Double.isNaN(data.parityVector)) {
            return;
        }
        md.append("**Parity of the harness's own legs with production's** (share of questions): vector leg ").append(pct(data.parityVector))
                .append(", text leg ").append(pct(data.parityText)).append(", fused list in the same order (CTRL against B0.rrf, the fusion before R2) ")
                .append(pct(data.parityControl)).append(", candidate pool in the same order (R2.union against B0) ")
                .append(pct(data.parityUnion)).append(".\n\n");
        if (data.parityVector < 0.98 || data.parityText < 0.98 || data.parityControl < 0.98 || data.parityUnion < 0.98) {
            md.append("**WARNING: a parity figure is under 98%.** Production's legs can be approximate (HNSW with relaxed order above 3,000 chunks, ")
                    .append("halfvec above 2,000 dimensions, capped term counts and a candidate limit above 20,000 chunks) while the harness's are exact, ")
                    .append("and equal scores may come in another order. Differences between B0 and R2.union, or B0.rrf and CTRL, are therefore the effect of the retrieval machinery, not ")
                    .append("of any variant; V1, V2, V4 and V2+V4 are compared with CTRL (the rerank combinations with CTRL+V3) and never with B0.\n\n");
        }
        if (!Double.isNaN(data.v0MeanCosine)) {
            md.append("Re-embedded original text (V0) against the stored vectors: mean cosine ").append(String.format(Locale.ROOT, "%.5f", data.v0MeanCosine))
                    .append(", minimum ").append(String.format(Locale.ROOT, "%.5f", data.v0MinCosine))
                    .append(". Below 1 the stored vectors came from another request (batching, truncation) than the gateway path V1 and V2 use; ")
                    .append("V1 and V2 are therefore also compared with V0.\n\n");
        }
    }

    private static void testSet(StringBuilder md, RunData data, Evaluation eval) {
        md.append("## Test set\n\n");
        List<String[]> rows = new ArrayList<>();
        int answerable = 0;
        int answerableTarget = 0;
        for (Question.TypeReport r : data.reports.values()) {
            if (r.type().answerable) {
                answerable += r.delivered();
                answerableTarget += r.target();
            }
            rows.add(new String[] {r.type().letter + " " + r.type().title, "" + r.target(), "" + r.minimum(), "" + r.candidates(),
                    r.dropped().isEmpty() ? "-" : r.dropped().toString(), pct(r.dropRate()), "" + r.validated(), "" + r.delivered(),
                    r.status()});
        }
        table(md, new String[] {"Type", "Target", "Minimum", "Candidates", "Dropped by reason", "Drop rate", "Valid", "Delivered", "Status"}, rows);
        md.append("\nAnswerable questions delivered: **").append(answerable).append("** (target ").append(answerableTarget).append(").\n");
        boolean short_ = data.reports.values().stream().anyMatch(r -> r.delivered() < r.target());
        if (short_) {
            md.append("\n**SHORTFALL.** The generator delivered fewer questions than the target for: ");
            data.reports.values().stream().filter(r -> r.delivered() < r.target())
                    .forEach(r -> md.append(r.type().letter).append(" (").append(r.delivered()).append('/').append(r.target()).append(", ").append(r.status()).append(") "));
            md.append("\nConfidence intervals of those types are wider than planned; a BELOW_MINIMUM type must not be read as a finding.\n");
        }
        md.append("\n### Lexical overlap of the questions with their sources\n\n");
        rows.clear();
        for (QuestionType t : QuestionType.values()) {
            double[] weighted = data.questions.stream().filter(q -> q.type() == t).mapToDouble(Question::overlap).toArray();
            double[] plain = data.questions.stream().filter(q -> q.type() == t).mapToDouble(Question::overlapPlain).toArray();
            rows.add(new String[] {t.letter + " " + t.title, "" + weighted.length, f(Stats.mean(weighted)), f(Stats.quantile(weighted, 0.5)),
                    f(Stats.quantile(weighted, 0.9)), f(Stats.mean(plain))});
        }
        table(md, new String[] {"Type", "Questions", "Mean (IDF-weighted)", "Median", "90th percentile", "Mean (plain)"}, rows);
        double[] all = eval.answerable.stream().mapToDouble(Question::overlap).toArray();
        md.append("\nOverlap terciles (answerable questions, IDF-weighted): lowest third up to ").append(f(Stats.quantile(all, 1.0 / 3)))
                .append(", middle third up to ").append(f(Stats.quantile(all, 2.0 / 3))).append(", highest above.\n");
        Set<UUID> sources = new HashSet<>();
        data.questions.forEach(q -> sources.addAll(q.sources()));
        md.append("\nQuestions come from ").append(sources.size()).append(" distinct source passages of ").append(data.corpus.passages.size())
                .append("; questions that share a source are not independent, and the confidence intervals resample questions as if they were.\n");
        if (!data.answerableAfterAll.isEmpty()) {
            md.append("\nUnanswerable candidates the pooled judgments found an answer for, so they were removed from (h):\n\n");
            data.answerableAfterAll.forEach(s -> md.append("- ").append(s).append('\n'));
        }
        md.append('\n');
    }

    /** With {@code --source-passages}: each source passage with the questions that were written from it and what happened to the others. */
    private static void sourcePassages(StringBuilder md, RunData data) {
        if (data.sourcePassages.isEmpty()) {
            return;
        }
        md.append("### Source passages and their questions\n\n");
        md.append("Each passage was asked for one question of every type; a candidate that was dropped is shown with its reason.\n\n");
        Set<String> delivered = new HashSet<>();
        data.questions.forEach(q -> delivered.add(q.id()));
        int number = 0;
        for (Corpus.Passage p : data.sourcePassages) {
            md.append("**").append(++number).append(". ").append(data.corpus.bookLabel(p.bookId())).append(", ")
                    .append(p.headingPath().isEmpty() ? "(no heading)" : p.headingPath()).append("** (passage ").append(p.ordinal())
                    .append(", ").append(p.kind().toLowerCase(Locale.ROOT)).append(", ").append(p.text().length()).append(" characters)\n\n");
            for (QuestionType t : QuestionType.values()) {
                List<QuestionFactory.Candidate> mine = data.candidates.stream()
                        .filter(c -> c.type() == t && c.sources().get(0).id().equals(p.id())).toList();
                for (QuestionFactory.Candidate c : mine) {
                    String text = c.text() == null ? "(no text)" : c.text().replace('\n', ' ');
                    md.append("- ").append(t.letter).append(": ")
                            .append(c.dropped() == null ? (delivered.contains(c.id()) ? "`" + c.id() + "` " + text : "not delivered (over quota): " + text)
                                    : "dropped " + c.dropped() + (c.text() == null ? "" : ": " + text))
                            .append('\n');
                }
            }
            md.append('\n');
        }
    }

    private static void judgments(StringBuilder md, RunData data, Evaluation eval) {
        md.append("## Relevance judgments\n\n");
        int[] grades = new int[4];
        int pairs = 0;
        for (Map<UUID, Judging.Judgment> m : data.judgments.values()) {
            for (Judging.Judgment j : m.values()) {
                pairs++;
                grades[j.grade() + 1]++;
            }
        }
        md.append("Pooled pairs judged: ").append(pairs).append(" (grade 0: ").append(grades[1]).append(", grade 1: ").append(grades[2])
                .append(", grade 2: ").append(grades[3]).append(", never graded: ").append(grades[0]).append(").\n\n");
        long sourcesConfirmed = 0;
        long sources = 0;
        long noRelevant = 0;
        for (Question q : eval.answerable) {
            for (UUID s : q.sources()) {
                sources++;
                if (eval.grades(q).getOrDefault(s, -1) == 2) {
                    sourcesConfirmed++;
                }
            }
            if (eval.pooledRelevant(q).isEmpty()) {
                noRelevant++;
            }
        }
        md.append("Source passages graded 2 by the judge: ").append(sourcesConfirmed).append(" of ").append(sources).append(" (")
                .append(pct(sources == 0 ? Double.NaN : sourcesConfirmed / (double) sources)).append("). Answerable questions with no passage graded 2 at all (left out of the pooled measures): ")
                .append(noRelevant).append(".\n\n");
        Evaluation.Agreement a = eval.agreement();
        md.append("Second judge (`").append(data.config.judge2Vendor).append('/').append(data.config.judge2Model).append("`) on ")
                .append(a.questions()).append(" questions (").append(a.pairs()).append(" pairs): exact agreement ").append(pct(a.exact()))
                .append("; Cohen's kappa (3 grades) **").append(f(a.kappa())).append("**; quadratic-weighted kappa ").append(f(a.quadraticKappa()))
                .append("; kappa of \"answers\" (grade 2 or not) ").append(f(a.kappaAnswers())).append(".\n\n");
        md.append("Pool depth ").append(data.config.poolDepth).append(" per variant. Share of each variant's top 10 and top 20 that carries a judgment ")
                .append("(an unjudged passage counts as not relevant in the pooled measures, so a variant is penalised where this is low). ")
                .append("A difference between two variants that is smaller than the gap in their judged shares is not a finding:\n\n");
        List<String[]> rows = new ArrayList<>();
        for (String v : data.lists.keySet()) {
            rows.add(new String[] {v, pct(eval.judgedShare(v, 10)), pct(eval.judgedShare(v, 20)), pct(eval.failedShare(v, 10))});
        }
        table(md, new String[] {"Variant", "Top 10 judged", "Top 20 judged", "Top 10 failed judgment (left out)"}, rows);
        md.append('\n');
    }

    private static void results(StringBuilder md, RunData data, Evaluation eval) {
        boolean strict = data.config.strictOnly;
        Metric[] metrics = eval.metrics();
        md.append("## Results on answerable questions\n\n");
        if (strict) {
            md.append("**How to read.** Every measure counts only the passage(s) a question was written from (*strict*): exact, but too low whenever another passage ")
                    .append("also answers the question, since a variant that finds an equally good passage gets no credit. There is no judge in this run, so nothing credits such answers. ")
                    .append(eval.answerable.size()).append(" answerable questions; means over questions, intervals are percentile bootstrap over questions.\n\n");
        } else {
            md.append("**How to read.** *Strict* recall counts only the passage(s) a question was written from: it is exact, but too low whenever another passage ")
                .append("also answers the question (a variant that finds an equally good passage gets no credit). *Pooled* recall counts every passage the judge graded 2 ")
                .append("among the pooled passages (the top 10 of every variant plus the sources): it credits such answers, but it only knows passages that some variant ranked ")
                .append("high, and an unjudged passage counts as not relevant. The judged shares (section on judgments) say how much of each variant's top 10 and top 20 was ")
                .append("judged: where they differ, pooled measures favour the variant with the higher share. Read both measures; when they disagree, that is the finding.\n\n");
        md.append(eval.answerable.size()).append(" answerable questions. Strict relevance: the source passage(s) of the question. Pooled relevance: every passage the judge graded 2 (")
                .append(eval.defined(Metric.RECALL10_POOLED)).append(" questions have one). nDCG uses the grades 0, 1, 2 as gains, discount 1/log2(rank+1), ideal ordering from the judged pool. ")
                .append("Means over questions; intervals are percentile bootstrap over questions.\n\n");
        }
        Map<String, Map<Metric, Stats.Interval>> headline = eval.headline();
        List<String[]> rows = new ArrayList<>();
        for (Map.Entry<String, Map<Metric, Stats.Interval>> e : headline.entrySet()) {
            List<String> row = new ArrayList<>();
            row.add(e.getKey());
            for (Metric m : metrics) {
                row.add(f(e.getValue().get(m).mean()));
            }
            rows.add(row.toArray(new String[0]));
        }
        List<String> head = new ArrayList<>();
        head.add("Variant");
        for (Metric m : metrics) {
            head.add(m.title);
        }
        table(md, head.toArray(new String[0]), rows);

        md.append("\n### With 95% confidence intervals\n\n");
        rows.clear();
        Metric[] key = strict ? Evaluation.STRICT : new Metric[] {Metric.RECALL10_STRICT, Metric.RECALL10_POOLED, Metric.NDCG10, Metric.MRR10_POOLED};
        for (Map.Entry<String, Map<Metric, Stats.Interval>> e : headline.entrySet()) {
            List<String> row = new ArrayList<>();
            row.add(e.getKey());
            for (Metric m : key) {
                row.add(ci(e.getValue().get(m)));
            }
            rows.add(row.toArray(new String[0]));
        }
        table(md, titles("Variant", key), rows);

        md.append("\n### Paired comparisons\n\n");
        md.append("Same questions, difference variant minus baseline. p: two-sided sign-flip randomisation test (").append(data.config.permutations)
                .append(" permutations, smallest possible p ").append(String.format(Locale.ROOT, "%.5f", 1.0 / (data.config.permutations + 1)))
                .append("); Holm: corrected over the variants of the family and the measure; d: Cohen's d of the paired differences. ")
                .append("Each family has its own baseline, the one that differs from its variants only by the change under test: the harness's legs are exact and ")
                .append("production's may be approximate, so a variant built from the harness's legs is never compared with B0.\n\n");
        Metric[] tested = strict ? Evaluation.STRICT : new Metric[] {Metric.NDCG10, Metric.RECALL10_POOLED, Metric.RECALL10_STRICT};
        Set<String> inFamily = new HashSet<>();
        for (Variants.Family family : java.util.stream.Stream.concat(Variants.FAMILIES.stream(), Variants.r2Families(data.config).stream()).toList()) {
            List<String> members = family.variants().stream().filter(v -> data.lists.containsKey(v)).toList();
            if (members.isEmpty() || !data.lists.containsKey(family.baseline())) {
                continue;
            }
            inFamily.addAll(members);
            md.append("**Family: ").append(family.title()).append(".** Baseline `").append(family.baseline()).append("`.\n\n");
            familyTable(md, eval, members, family.baseline(), tested, true);
            md.append('\n');
        }
        List<String> descriptive = new ArrayList<>();
        for (String v : data.lists.keySet()) {
            if (!v.equals(Variants.B0) && !v.equals(Variants.V0) && !inFamily.contains(v) && !eval.isSelected(v)) {
                descriptive.add(v);
            }
        }
        md.append("**Not in a family (descriptive, against B0; p values are not corrected).** CTRL against B0 is the effect of exact against production's ")
                .append("retrieval machinery; V0 against CTRL (below) is the effect of re-embedding; B0+F and its port are the retriever with the relevance filter; V4.only is the question leg alone.\n\n");
        familyTable(md, eval, descriptive, Variants.B0, tested, false);
        if (data.lists.containsKey(Variants.V0) && data.lists.containsKey(Variants.CONTROL)) {
            md.append("\nRe-embedding only (V0 against CTRL):\n\n");
            familyTable(md, eval, List.of(Variants.V0), Variants.CONTROL, tested, false);
        }
        heldOut(md, data, eval, tested);

        md.append("\n### By question type, book and lexical overlap\n\n");
        md.append(strict ? "Recall@10 strict with 95% interval; MRR@10 strict next to it. A group is small: read intervals, not point values.\n\n"
                : "nDCG@10 with 95% interval; pooled Recall@10 in brackets. A group is small: read intervals, not point values.\n\n");
        for (Evaluation.Group g : eval.groups()) {
            md.append("**").append(g.kind()).append(": ").append(g.label()).append("** (").append(g.indices().length).append(" questions)\n\n");
            rows.clear();
            for (String v : data.lists.keySet()) {
                if (v.contains("+F")) {
                    continue;
                }
                if (strict) {
                    rows.add(new String[] {v, ci(eval.interval(Metric.RECALL10_STRICT, v, g)),
                            f(Stats.mean(Stats.defined(Evaluation.select(eval.values(Metric.MRR10_STRICT, v), g.indices()))))});
                    continue;
                }
                Stats.Interval nd = eval.interval(Metric.NDCG10, v, g);
                double recall = Stats.mean(Stats.defined(Evaluation.select(eval.values(Metric.RECALL10_POOLED, v), g.indices())));
                rows.add(new String[] {v, ci(nd), f(recall)});
            }
            table(md, strict ? new String[] {"Variant", "Recall@10 strict", "MRR@10 strict"} : new String[] {"Variant", "nDCG@10", "Recall@10 pooled"}, rows);
            md.append('\n');
        }
    }

    private static void familyTable(StringBuilder md, Evaluation eval, List<String> members, String baseline, Metric[] tested, boolean holm) {
        Map<Metric, Map<String, Stats.Comparison>> comparisons = new LinkedHashMap<>();
        Map<Metric, Map<String, Double>> adjusted = new LinkedHashMap<>();
        for (Metric m : tested) {
            Map<String, Stats.Comparison> byVariant = new LinkedHashMap<>();
            for (String v : members) {
                byVariant.put(v, eval.compare(m, v, baseline));
            }
            comparisons.put(m, byVariant);
            Map<String, Double> map = new LinkedHashMap<>();
            if (holm && !members.isEmpty()) {
                double[] corrected = Stats.holm(members.stream().mapToDouble(v -> byVariant.get(v).pValue()).toArray());
                for (int i = 0; i < members.size(); i++) {
                    map.put(members.get(i), corrected[i]);
                }
            }
            adjusted.put(m, map);
        }
        List<String[]> rows = new ArrayList<>();
        for (String v : members) {
            List<String> row = new ArrayList<>();
            row.add(v);
            for (Metric m : tested) {
                Stats.Comparison c = comparisons.get(m).get(v);
                Double h = adjusted.get(m).get(v);
                row.add(String.format(Locale.ROOT, "%+.3f [%+.3f, %+.3f]; p %s; Holm %s; d %.2f", c.meanDifference(), c.low(), c.high(),
                        p(c.pValue()), h == null ? "-" : p(h), c.effectSize()));
            }
            rows.add(row.toArray(new String[0]));
        }
        table(md, titles("Variant minus " + baseline, tested), rows);
    }

    /** The retriever with the relevance filter: the variant chosen on one half of the questions, measured on the other. */
    private static void heldOut(StringBuilder md, RunData data, Evaluation eval, Metric[] tested) {
        String chosen = data.variantOfFilter;
        if (chosen == null) {
            return;
        }
        md.append("\n### The retriever with the relevance filter, on a held-out half\n\n");
        md.append("The answerable questions were split by seed into a selection half (").append(data.selectionHalf.size())
                .append(" questions) and a measurement half (").append(data.measurementHalf.size()).append("). The variant that gets the filter measured next to B0 was chosen on the selection half by the strict ")
                .append("measures (Recall@10, then MRR@10): `").append(chosen).append("`. Everything below is on the measurement half, which took no part in the choice. ")
                .append("The production retriever (B0+F) is measured as it is; the port is this harness's copy of its selection and filter, applied to another candidate list.\n\n");
        List<String> lists = new ArrayList<>();
        lists.add("B0+F");
        lists.add("B0+F(port)");
        String selected = eval.selectedName();
        if (selected != null && data.lists.containsKey(selected)) {
            lists.add(selected);
        } else {
            md.append("B0 was the best variant on the selection half, so no other variant has the filter measured.\n\n");
        }
        List<String[]> rows = new ArrayList<>();
        Metric[] shown = data.config.strictOnly ? new Metric[] {Metric.RECALL10_STRICT, Metric.MRR10_STRICT, Metric.HIT1_STRICT}
                : new Metric[] {Metric.RECALL10_STRICT, Metric.RECALL10_POOLED, Metric.NDCG10, Metric.MRR10_POOLED};
        for (String v : lists) {
            if (!data.lists.containsKey(v)) {
                continue;
            }
            List<String> row = new ArrayList<>();
            row.add(v);
            for (Metric m : shown) {
                row.add(ci(eval.intervalHeldOut(m, v)));
            }
            rows.add(row.toArray(new String[0]));
        }
        table(md, titles("List (measurement half)", shown), rows);
        if (selected != null && data.lists.containsKey(selected) && data.lists.containsKey("B0+F(port)")) {
            md.append("\n`").append(selected).append("` minus `B0+F(port)` on the measurement half:\n\n");
            rows.clear();
            List<String> row = new ArrayList<>();
            row.add(selected);
            for (Metric m : tested) {
                Stats.Comparison c = eval.compareHeldOut(m, selected, "B0+F(port)");
                row.add(String.format(Locale.ROOT, "%+.3f [%+.3f, %+.3f]; p %s; d %.2f", c.meanDifference(), c.low(), c.high(), p(c.pValue()), c.effectSize()));
            }
            rows.add(row.toArray(new String[0]));
            table(md, titles("List", tested), rows);
        }
        md.append('\n');
    }

    private static void unanswerable(StringBuilder md, RunData data, Evaluation eval) {
        md.append("## Unanswerable questions (h): does the top score tell?\n\n");
        md.append(eval.unanswerable.size() - eval.undetermined().size()).append(" unanswerable and ").append(eval.answerable.size())
                .append(" answerable questions. AUC: the chance that a random answerable question has a higher best score than a random unanswerable one (0.5 = no information). ")
                .append(eval.undetermined().isEmpty() ? "" : eval.undetermined().size() + " further unanswerable questions are undetermined (their pool holds a passage whose judgment failed, which may answer them) and are left out. ")
                .append("The scores of B0, B0.vec and R2.union are cosine similarities; those of B0.rrf, V1, V2, V4 combinations are reciprocal-rank-fusion sums (they depend on rank agreement, not on similarity); V3 variants are reranker scores.\n\n");
        List<String[]> rows = new ArrayList<>();
        for (String v : data.lists.keySet()) {
            if (v.contains("+F")) {
                continue;
            }
            Evaluation.Separation s = eval.separation(v);
            rows.add(new String[] {v, ci(s.auc()), f(Stats.quantile(s.answerableScores(), 0.5)), f(Stats.quantile(s.answerableScores(), 0.25)) + " - " + f(Stats.quantile(s.answerableScores(), 0.75)),
                    f(Stats.quantile(s.unanswerableScores(), 0.5)), f(Stats.quantile(s.unanswerableScores(), 0.25)) + " - " + f(Stats.quantile(s.unanswerableScores(), 0.75))});
        }
        table(md, new String[] {"Variant", "AUC [95% CI]", "Answerable median", "Answerable quartiles", "Unanswerable median", "Unanswerable quartiles"}, rows);
        md.append('\n');
    }

    private static void latency(StringBuilder md, RunData data, Evaluation eval) {
        md.append("## Latency per query\n\n");
        md.append("**The latency of the harness's legs is not comparable with B0's.** B0, B0.vec and B0.txt are production's search (HNSW index, the planner's choice, a ")
                .append("connection pool); CTRL, V0, V1, V2, V4 and their combinations read the evaluation's own tables with an exact sequential scan. A difference between a ")
                .append("harness variant and B0 is the difference between the two machineries and says nothing about a variant. Only the rerank call time is meaningful: it is what a reranker adds ")
                .append("to a query, whatever the legs.\n\n");
        md.append("Measured one query at a time on the first ").append(data.config.latencyQuestions)
                .append(" questions (query embedding excluded: it is the same for every variant). \"Own\" is the time of the variant's legs; rerank variants show the time of the rerank call ")
                .append("separately, taken from the call that produced the scores.\n\n");
        List<String[]> rows = new ArrayList<>();
        for (String v : data.millis.keySet()) {
            double[] own = data.millis.get(v).values().stream().mapToDouble(Long::doubleValue).toArray();
            double[] rr = data.rerankMillis.get(v).values().stream().mapToDouble(Long::doubleValue).toArray();
            if (own.length == 0) {
                continue;
            }
            rows.add(new String[] {v, f1(Stats.quantile(own, 0.5)), f1(Stats.quantile(own, 0.95)), f1(Stats.quantile(rr, 0.5))});
        }
        table(md, new String[] {"Variant", "Own median ms (not comparable between machineries)", "Own p95 ms", "Rerank call median ms"}, rows);
        md.append('\n');
    }

    private static void indexCost(StringBuilder md, RunData data, IndexBuilder.Summary built, EvalConfig config) {
        md.append("## Index-time cost\n\n");
        if (built == null) {
            md.append("Not built.\n\n");
            return;
        }
        Map<String, Ledger.Phase> phases = data.ledger.snapshot();
        long n = built.passages();
        long vectorBytes = built.vectorBytesPerVector();
        md.append("Per variant, for the ").append(n).append(" passages of this library, from the call log of the index phases (cached results keep the price they had when they were made), ")
                .append("and extrapolated to ").append(config.extrapolatePassages).append(" passages. A vector is ").append(vectorBytes)
                .append(" bytes (").append(data.corpus.dimensions).append(" float32 plus the pgvector header); the HNSW index is not counted.\n\n");
        List<String[]> rows = new ArrayList<>();
        double scale = config.extrapolatePassages / (double) Math.max(1, n);
        rows.add(costRow("V0 original text re-embedded (baseline of V1 and V2, not a candidate)", phases, List.of("v0.embed"), n, 0, vectorBytes, scale, "-"));
        rows.add(costRow("V1 prefix embedding", phases, List.of("v1.embed"), n, 0, vectorBytes, scale, "-"));
        rows.add(costRow("V2 context + embedding", phases, List.of("v2.context", "v2.embed"), n, 0, vectorBytes, scale,
                String.format(Locale.ROOT, "%.0f chars/passage", built.contextChars() / (double) Math.max(1, n))));
        rows.add(costRow("V4 questions + embedding", phases, List.of("v4.questions", "v4.embed"), built.questions(), 0, vectorBytes, scale,
                String.format(Locale.ROOT, "%.1f questions/passage", built.questions() / (double) Math.max(1, n))));
        rows.add(costRow("V2+V4", phases, List.of("v2.context", "v2.embed", "v4.questions", "v4.embed"), n + built.questions(), 0, vectorBytes, scale, "-"));
        table(md, new String[] {"Variant", "Calls", "Tokens in / out", "USD", "New vectors", "Vector bytes", "USD at scale", "Vector GB at scale (alongside the base vectors)", "Note"}, rows);
        md.append("\nV1 and V2 vectors replace the base vectors when they are adopted (the net extra vector storage is then 0 and the GB column is what both sets would take side by side); V4 vectors are always extra. ")
                .append("The base vectors of this library: ").append(n).append(" x ").append(vectorBytes).append(" bytes; at ").append(config.extrapolatePassages)
                .append(" passages ").append(String.format(Locale.ROOT, "%.2f GB", config.extrapolatePassages * (double) vectorBytes / 1e9)).append(".\n");
        md.append("V3 has no index cost; its query-time cost is the rerank price of ").append(config.rerankCandidates).append(" passages per query: about ")
                .append(String.format(Locale.ROOT, "$%.5f", config.rerankCandidates * avgTokens(data) * config.price(config.rerankModel).input / 1e6)).append(" per query.\n\n");
    }

    private static double avgTokens(RunData data) {
        return data.corpus.passages.stream().mapToLong(p -> Tokens.estimate(p.text())).average().orElse(0);
    }

    private static String[] costRow(String name, Map<String, Ledger.Phase> phases, List<String> names, long newVectors, long unused,
            long vectorBytes, double scale, String note) {
        long calls = 0;
        long in = 0;
        long out = 0;
        double usd = 0;
        for (String p : names) {
            Ledger.Phase phase = phases.get(p);
            if (phase != null) {
                calls += phase.total();
                in += phase.inputTokens.get();
                out += phase.outputTokens.get();
                usd += phase.usdTotal();
            }
        }
        return new String[] {name, "" + calls, in + " / " + out, String.format(Locale.ROOT, "$%.4f", usd), "" + newVectors,
                (newVectors * vectorBytes / 1_000_000) + " MB", String.format(Locale.ROOT, "$%.0f", usd * scale),
                String.format(Locale.ROOT, "%.2f", newVectors * scale * vectorBytes / 1e9), note};
    }

    private static void spend(StringBuilder md, RunData data) {
        md.append("## Calls and spend by phase\n\n");
        List<String[]> rows = new ArrayList<>();
        double total = 0;
        double paid = 0;
        for (Map.Entry<String, Ledger.Phase> e : data.ledger.snapshot().entrySet()) {
            Ledger.Phase p = e.getValue();
            rows.add(new String[] {e.getKey(), "" + p.calls.get(), "" + p.cached.get(), p.inputTokens.get() + " / " + p.outputTokens.get(),
                    String.format(Locale.ROOT, "$%.4f", p.usdTotal()), String.format(Locale.ROOT, "$%.4f", p.usdPaidNow())});
            total += p.usdTotal();
            paid += p.usdPaidNow();
        }
        rows.add(new String[] {"**total**", "", "", "", String.format(Locale.ROOT, "$%.4f", total), String.format(Locale.ROOT, "$%.4f", paid)});
        table(md, new String[] {"Phase", "Calls this run", "From cache", "Tokens in / out", "USD all results", "USD paid this run"}, rows);
        md.append("\nPrices are the table of the configuration (USD per million tokens). The tokens of the retriever's own calls (its query embedding and its relevance decisions) ")
                .append("and of calls that failed or were retried are those of the application's call log for this run, so a phase can include calls that produced no result.\n");
        if (data.audit != null && !data.audit.unpriced().isEmpty()) {
            md.append("\nWARNING: no price in the table for the logged model(s) ").append(data.audit.unpriced()).append("; the fallback price was used.\n");
        }
        md.append('\n');
    }

    private static void checks(StringBuilder md, RunData data, Evaluation eval) {
        md.append("## Checks of the machinery and caveats\n\n");
        data.fidelity.forEach((k, v) -> md.append("- ").append(k).append(": **").append(pct(v)).append("**\n"));
        if (data.variantOfFilter != null) {
            md.append("- The best variant on the selection half by the strict measures (Recall@10, then MRR@10) was `").append(data.variantOfFilter)
                    .append("`; the retriever with the relevance filter is measured for B0 (the real retriever and the port) and for it (the port), on the measurement half. ")
                    .append("Results of the +F rows are one chunk per result, neighbour expansion off.\n");
        }
        if (data.config.strictOnly) {
            md.append("- Strict-only: nothing was judged. A variant that retrieves another passage that answers the question just as well scores 0 for it.\n");
        } else {
            md.append("- Pooling bias: passages that no variant ranked in its top ").append(data.config.poolDepth)
                    .append(" were never judged; the pooled Recall@20 and the nDCG treat them as not relevant.\n");
            md.append("- Test questions are written by a different model family from the index questions (V4) and from the judges; the judge of the pooled relevance is Anthropic, as is the V2/V4 text generator: ")
                    .append("read the second-judge kappa before trusting differences between V2/V4 and the others.\n");
        }
        md.append("- A reranker scores each (query, passage) pair on its own; scores are cached per pair and reused across variants.\n");
        md.append("- Multiple comparisons: p-values are corrected over the variants of one measure only (Holm), not over measures or groups.\n\n");
    }

    // ----- spot check

    static String spotCheck(RunData data, EvalConfig config) {
        List<String[]> pairs = new ArrayList<>();
        for (Map.Entry<String, Map<UUID, Judging.Judgment>> e : data.judgments.entrySet()) {
            for (Map.Entry<UUID, Judging.Judgment> j : e.getValue().entrySet()) {
                pairs.add(new String[] {e.getKey(), j.getKey().toString()});
            }
        }
        java.util.Collections.shuffle(pairs, new Random(config.seed ^ 0x5B0CL));
        Map<String, Question> questions = new LinkedHashMap<>();
        data.questions.forEach(q -> questions.put(q.id(), q));
        StringBuilder md = new StringBuilder("# Spot check of relevance judgments\n\nGrades: 2 = answers, 1 = partly, 0 = not relevant. Write your own grade in the last column.\n\n");
        int shown = 0;
        for (String[] pair : pairs) {
            if (shown >= config.spotCheckSize) {
                break;
            }
            Question q = questions.get(pair[0]);
            if (q == null) {
                continue;
            }
            UUID id = UUID.fromString(pair[1]);
            Corpus.Passage p = data.corpus.byId.get(id);
            Judging.Judgment j = data.judgments.get(pair[0]).get(id);
            shown++;
            md.append("## ").append(shown).append(". ").append(q.id()).append(" (type ").append(q.type().letter).append(")\n\n");
            md.append("**Question:** ").append(q.text()).append("\n\n");
            md.append("**Passage** (").append(p.prefix()).append("):\n\n> ").append(p.text().length() > 1200 ? p.text().substring(0, 1200) + "…" : p.text()).append("\n\n");
            md.append("**Judge:** ").append(j.grade()).append(" - ").append(j.rationale()).append(q.sources().contains(id) ? " (the source passage)" : "")
                    .append("\n\n**Your grade:** ____\n\n");
        }
        return md.toString();
    }

    // ----- formatting

    static void table(StringBuilder md, String[] header, List<String[]> rows) {
        md.append("| ").append(String.join(" | ", header)).append(" |\n|");
        for (int i = 0; i < header.length; i++) {
            md.append("---|");
        }
        md.append('\n');
        for (String[] row : rows) {
            md.append("| ").append(String.join(" | ", row)).append(" |\n");
        }
    }

    static String f(double v) {
        return Double.isNaN(v) ? "n/a" : String.format(Locale.ROOT, "%.3f", v);
    }

    static String f1(double v) {
        return Double.isNaN(v) ? "n/a" : String.format(Locale.ROOT, "%.1f", v);
    }

    static String pct(double v) {
        return Double.isNaN(v) ? "n/a" : String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    static String p(double v) {
        return v < 0.0001 ? "<0.0001" : String.format(Locale.ROOT, "%.4f", v);
    }

    static String ci(Stats.Interval i) {
        return Double.isNaN(i.mean()) ? "n/a" : String.format(Locale.ROOT, "%.3f [%.3f, %.3f]", i.mean(), i.low(), i.high());
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
