package retrievaleval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-question metric values of every variant over the answerable questions, groups of questions and the statistics
 * built on them. "Strict" relevance is the source passage(s) of the question; "pooled" relevance is every passage the
 * judge graded 2. A metric that is undefined for a question (nothing relevant) is NaN and the question is left out of
 * that metric.
 */
final class Evaluation {

    enum Metric {
        RECALL5_STRICT("Recall@5 strict"), RECALL10_STRICT("Recall@10 strict"), RECALL20_STRICT("Recall@20 strict"),
        RECALL5_POOLED("Recall@5 pooled"), RECALL10_POOLED("Recall@10 pooled"), RECALL20_POOLED("Recall@20 pooled"),
        MRR10_STRICT("MRR@10 strict"), MRR10_POOLED("MRR@10 pooled"), NDCG10("nDCG@10 (graded, pooled)"),
        HIT1_STRICT("hit@1 strict"), HIT1_POOLED("hit@1 pooled"), RECALL60_STRICT("Recall@60 strict");

        final String title;

        Metric(String title) {
            this.title = title;
        }
    }

    /** A group of questions: a type, a book or a tercile of lexical overlap. */
    record Group(String kind, String label, int[] indices) {
    }

    /** The measures that need no judgment: the source passage of the question is the only relevant passage. */
    static final Metric[] STRICT = {Metric.RECALL5_STRICT, Metric.RECALL10_STRICT, Metric.RECALL20_STRICT, Metric.RECALL60_STRICT,
            Metric.MRR10_STRICT, Metric.HIT1_STRICT};

    final RunData data;
    final List<Question> answerable;
    final List<Question> unanswerable;
    private final Map<String, Map<UUID, Integer>> grades = new HashMap<>();
    private final Map<String, Set<UUID>> pooledRelevant = new HashMap<>();
    private final Map<String, Set<UUID>> failed = new HashMap<>();
    private final Map<String, Map<Metric, double[]>> cache = new HashMap<>();

    Evaluation(RunData data) {
        this.data = data;
        this.answerable = data.questions.stream().filter(q -> q.type().answerable).toList();
        this.unanswerable = data.questions.stream().filter(q -> !q.type().answerable).toList();
        for (Question q : data.questions) {
            Map<UUID, Integer> g = new HashMap<>();
            Set<UUID> relevant = new HashSet<>();
            Set<UUID> unjudged = new HashSet<>();
            data.judgments.getOrDefault(q.id(), Map.of()).forEach((id, j) -> {
                if (j.grade() < 0) {
                    unjudged.add(id);
                } else {
                    g.put(id, j.grade());
                    if (j.grade() == 2) {
                        relevant.add(id);
                    }
                }
            });
            grades.put(q.id(), g);
            pooledRelevant.put(q.id(), relevant);
            failed.put(q.id(), unjudged);
        }
    }

    Set<UUID> pooledRelevant(Question q) {
        return pooledRelevant.get(q.id());
    }

    /** Passages of the question's pool whose judgment failed: they have no grade, relevant or not. */
    Set<UUID> failedJudgments(Question q) {
        return failed.get(q.id());
    }

    /**
     * The list for the measures that need a judgment (pooled recall, MRR and hit, nDCG): the passages whose judgment failed
     * are removed for every variant alike (they are in the shared pool), so none of them counts as not relevant. Strict
     * measures do not use a judgment and keep the whole list.
     */
    List<UUID> rankedJudged(String variant, Question q) {
        Set<UUID> unjudged = failedJudgments(q);
        List<UUID> ranked = ranked(variant, q);
        return unjudged.isEmpty() ? ranked : ranked.stream().filter(id -> !unjudged.contains(id)).toList();
    }

    Map<UUID, Integer> grades(Question q) {
        return grades.get(q.id());
    }

    List<UUID> ranked(String variant, Question q) {
        List<Fusion.Ranked> list = data.lists.get(variant).getOrDefault(q.id(), List.of());
        return list.stream().map(Fusion.Ranked::chunkId).toList();
    }

    double value(Metric metric, String variant, Question q) {
        List<UUID> ranked = ranked(variant, q);
        List<UUID> judged = rankedJudged(variant, q);
        Set<UUID> strict = new HashSet<>(q.sources());
        Set<UUID> pooled = pooledRelevant(q);
        return switch (metric) {
            case RECALL5_STRICT -> Metrics.recallAtK(ranked, strict, 5);
            case RECALL10_STRICT -> Metrics.recallAtK(ranked, strict, 10);
            case RECALL20_STRICT -> Metrics.recallAtK(ranked, strict, 20);
            case RECALL60_STRICT -> Metrics.recallAtK(ranked, strict, 60);
            case RECALL5_POOLED -> Metrics.recallAtK(judged, pooled, 5);
            case RECALL10_POOLED -> Metrics.recallAtK(judged, pooled, 10);
            case RECALL20_POOLED -> Metrics.recallAtK(judged, pooled, 20);
            case MRR10_STRICT -> Metrics.reciprocalRankAtK(ranked, strict, 10);
            case MRR10_POOLED -> Metrics.reciprocalRankAtK(judged, pooled, 10);
            case NDCG10 -> Metrics.ndcgAtK(judged, grades(q), 10);
            case HIT1_STRICT -> Metrics.hitAt1(ranked, strict);
            case HIT1_POOLED -> Metrics.hitAt1(judged, pooled);
        };
    }

    /** One value per answerable question, in the order of {@link #answerable}. */
    double[] values(Metric metric, String variant) {
        return cache.computeIfAbsent(variant, v -> new HashMap<>()).computeIfAbsent(metric, m -> {
            double[] values = new double[answerable.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = value(m, variant, answerable.get(i));
            }
            return values;
        });
    }

    static double[] select(double[] values, int[] indices) {
        double[] out = new double[indices.length];
        for (int i = 0; i < indices.length; i++) {
            out[i] = values[indices[i]];
        }
        return out;
    }

    /** Groups of the answerable questions: by type, by book of the first source and by tercile of lexical overlap. */
    List<Group> groups() {
        List<Group> groups = new ArrayList<>();
        for (QuestionType type : QuestionType.values()) {
            if (type.answerable) {
                groups.add(new Group("type", type.letter + " " + type.title, indices(q -> q.type() == type)));
            }
        }
        for (UUID book : data.corpus.books()) {
            groups.add(new Group("book", data.corpus.bookLabel(book), indices(q -> data.corpus.byId.get(q.sources().get(0)).bookId().equals(book))));
        }
        double[] overlap = answerable.stream().mapToDouble(Question::overlap).toArray();
        int[] tercile = Stats.terciles(overlap);
        String[] names = {"low overlap (lowest third)", "middle overlap", "high overlap (highest third)"};
        for (int t = 0; t < 3; t++) {
            int target = t;
            List<Integer> list = new ArrayList<>();
            for (int i = 0; i < tercile.length; i++) {
                if (tercile[i] == target) {
                    list.add(i);
                }
            }
            groups.add(new Group("overlap", names[t], list.stream().mapToInt(Integer::intValue).toArray()));
        }
        return groups;
    }

    private int[] indices(java.util.function.Predicate<Question> test) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < answerable.size(); i++) {
            if (test.test(answerable.get(i))) {
                list.add(i);
            }
        }
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    long seedFor(String... parts) {
        return data.config.seed ^ Json.sha256(String.join("|", parts)).hashCode();
    }

    Stats.Interval interval(Metric metric, String variant) {
        return Stats.bootstrap(values(metric, variant), data.config.bootstrapResamples, seedFor(metric.name(), variant),
                data.config.confidence);
    }

    Stats.Interval interval(Metric metric, String variant, Group group) {
        return Stats.bootstrap(select(values(metric, variant), group.indices()), data.config.bootstrapResamples,
                seedFor(metric.name(), variant, group.kind(), group.label()), data.config.confidence);
    }

    /** Comparison with the baseline on one metric, same questions. */
    Stats.Comparison compare(Metric metric, String variant, String baseline) {
        return Stats.compare(values(metric, variant), values(metric, baseline), data.config.bootstrapResamples,
                data.config.permutations, seedFor("compare", metric.name(), variant), data.config.confidence);
    }

    /** The variant the retriever with the relevance filter was measured for, as a list name; null when it was B0 or not measured. */
    String selectedName() {
        String chosen = data.variantOfFilter;
        return chosen == null || chosen.equals(Variants.B0) ? null : chosen + "+F(port)";
    }

    /** True for the list of the variant that was chosen on the selection half: it is only reported on the other half. */
    boolean isSelected(String variant) {
        return variant.equals(selectedName());
    }

    /** The values of the answerable questions of the measurement half only (the half the choice of the variant did not see). */
    double[] heldOut(double[] values) {
        List<Integer> keep = new ArrayList<>();
        for (int i = 0; i < answerable.size(); i++) {
            if (data.measurementHalf.contains(answerable.get(i).id())) {
                keep.add(i);
            }
        }
        return select(values, keep.stream().mapToInt(Integer::intValue).toArray());
    }

    Stats.Interval intervalHeldOut(Metric metric, String variant) {
        return Stats.bootstrap(heldOut(values(metric, variant)), data.config.bootstrapResamples,
                seedFor(metric.name(), variant, "held-out"), data.config.confidence);
    }

    Stats.Comparison compareHeldOut(Metric metric, String variant, String baseline) {
        return Stats.compare(heldOut(values(metric, variant)), heldOut(values(metric, baseline)), data.config.bootstrapResamples,
                data.config.permutations, seedFor("compare-held-out", metric.name(), variant), data.config.confidence);
    }

    /** How many answerable questions have the metric defined (something relevant). */
    int defined(Metric metric) {
        String any = data.lists.keySet().iterator().next();
        return Stats.defined(values(metric, any)).length;
    }

    /** Share of the top k of a variant that carries a judgment, over all answerable and unanswerable questions. */
    double judgedShare(String variant, int k) {
        long judged = 0;
        long total = 0;
        for (Question q : data.questions) {
            List<UUID> top = ranked(variant, q);
            for (int i = 0; i < Math.min(k, top.size()); i++) {
                total++;
                if (grades(q).containsKey(top.get(i))) {
                    judged++;
                }
            }
        }
        return total == 0 ? Double.NaN : judged / (double) total;
    }

    /** Share of the top k of a variant whose judgment failed (and which therefore count in no pooled measure). */
    double failedShare(String variant, int k) {
        long failedCount = 0;
        long total = 0;
        for (Question q : data.questions) {
            List<UUID> top = ranked(variant, q);
            for (int i = 0; i < Math.min(k, top.size()); i++) {
                total++;
                if (failedJudgments(q).contains(top.get(i))) {
                    failedCount++;
                }
            }
        }
        return total == 0 ? Double.NaN : failedCount / (double) total;
    }

    /** Unanswerable questions whose pool holds a passage that could not be judged: it may answer, so they are undetermined. */
    List<Question> undetermined() {
        return unanswerable.stream().filter(q -> !failedJudgments(q).isEmpty()).toList();
    }

    /** The score of the best passage of a variant for each question; 0 when the variant found nothing. */
    double topScore(String variant, Question q) {
        List<Fusion.Ranked> list = data.lists.get(variant).getOrDefault(q.id(), List.of());
        return list.isEmpty() ? 0 : list.get(0).score();
    }

    /** What the top score says about answerability: AUC of "answerable has the higher score" and the two distributions. */
    record Separation(Stats.Interval auc, double[] answerableScores, double[] unanswerableScores) {
    }

    Separation separation(String variant) {
        double[] positive = answerable.stream().mapToDouble(q -> topScore(variant, q)).toArray();
        double[] negative = unanswerable.stream().filter(q -> failedJudgments(q).isEmpty()).mapToDouble(q -> topScore(variant, q)).toArray();
        return new Separation(Stats.aucInterval(positive, negative, data.config.bootstrapResamples,
                seedFor("auc", variant), data.config.confidence), positive, negative);
    }

    /** Agreement of the two judges over the pairs both graded: kappa, quadratic kappa, kappa of "answers" (grade 2). */
    record Agreement(int pairs, int questions, double kappa, double quadraticKappa, double kappaAnswers, double exact) {
    }

    Agreement agreement() {
        List<Integer> a = new ArrayList<>();
        List<Integer> b = new ArrayList<>();
        for (Map.Entry<String, Map<UUID, Judging.Judgment>> entry : data.judgments2.entrySet()) {
            Map<UUID, Judging.Judgment> first = data.judgments.getOrDefault(entry.getKey(), Map.of());
            entry.getValue().forEach((id, second) -> {
                Judging.Judgment one = first.get(id);
                if (one != null && one.grade() >= 0 && second.grade() >= 0) {
                    a.add(one.grade());
                    b.add(second.grade());
                }
            });
        }
        int[] x = a.stream().mapToInt(Integer::intValue).toArray();
        int[] y = b.stream().mapToInt(Integer::intValue).toArray();
        int[] bx = java.util.Arrays.stream(x).map(g -> g == 2 ? 1 : 0).toArray();
        int[] by = java.util.Arrays.stream(y).map(g -> g == 2 ? 1 : 0).toArray();
        long same = 0;
        for (int i = 0; i < x.length; i++) {
            same += x[i] == y[i] ? 1 : 0;
        }
        return new Agreement(x.length, data.judgments2.size(), Stats.kappa(x, y, 3), Stats.quadraticKappa(x, y, 3),
                Stats.kappa(bx, by, 2), x.length == 0 ? Double.NaN : same / (double) x.length);
    }

    /** The measures of this run: all of them, or only the strict ones without a judge. */
    Metric[] metrics() {
        return data.config.strictOnly ? STRICT : Metric.values();
    }

    /** Variant -> metric -> interval of the headline table. */
    Map<String, Map<Metric, Stats.Interval>> headline() {
        Map<String, Map<Metric, Stats.Interval>> table = new LinkedHashMap<>();
        for (String variant : data.lists.keySet()) {
            if (isSelected(variant)) {
                continue; // reported on the held-out half only
            }
            Map<Metric, Stats.Interval> row = new LinkedHashMap<>();
            for (Metric m : metrics()) {
                row.put(m, interval(m, variant));
            }
            table.put(variant, row);
        }
        return table;
    }
}
