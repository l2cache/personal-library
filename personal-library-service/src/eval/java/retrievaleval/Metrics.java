package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ranking metrics of one question. A ranked list is read from the top; a passage that occurs twice counts at its first
 * place only; a list shorter than k is read to its end. A metric that is undefined for the question (no relevant
 * passage) is {@code NaN}: the caller excludes the question from that metric and counts it, it is never scored as 0.
 */
final class Metrics {

    private Metrics() {
    }

    static <T> List<T> distinct(List<T> ranked) {
        return new ArrayList<>(new LinkedHashSet<>(ranked));
    }

    /** The share of the relevant passages that are among the first k. NaN when nothing is relevant. */
    static <T> double recallAtK(List<T> ranked, Set<T> relevant, int k) {
        if (relevant.isEmpty()) {
            return Double.NaN;
        }
        List<T> top = distinct(ranked);
        int found = 0;
        for (int i = 0; i < Math.min(k, top.size()); i++) {
            if (relevant.contains(top.get(i))) {
                found++;
            }
        }
        return found / (double) relevant.size();
    }

    /** 1 / rank of the first relevant passage within the first k, else 0. NaN when nothing is relevant. */
    static <T> double reciprocalRankAtK(List<T> ranked, Set<T> relevant, int k) {
        if (relevant.isEmpty()) {
            return Double.NaN;
        }
        List<T> top = distinct(ranked);
        for (int i = 0; i < Math.min(k, top.size()); i++) {
            if (relevant.contains(top.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0;
    }

    /** 1 when the first passage is relevant, else 0. NaN when nothing is relevant. */
    static <T> double hitAt1(List<T> ranked, Set<T> relevant) {
        if (relevant.isEmpty()) {
            return Double.NaN;
        }
        List<T> top = distinct(ranked);
        return !top.isEmpty() && relevant.contains(top.get(0)) ? 1 : 0;
    }

    /**
     * Normalised discounted cumulative gain with graded relevance: gain = the grade (0, 1, 2), discount
     * {@code 1 / log2(rank + 1)}. The ideal list is the judged passages of the question in descending grade; a passage
     * without a judgment has grade 0. NaN when no passage has a grade above 0.
     */
    static <T> double ndcgAtK(List<T> ranked, Map<T, Integer> grades, int k) {
        List<Integer> ideal = new ArrayList<>(grades.values().stream().filter(g -> g > 0).toList());
        if (ideal.isEmpty()) {
            return Double.NaN;
        }
        ideal.sort(java.util.Comparator.reverseOrder());
        double idcg = 0;
        for (int i = 0; i < Math.min(k, ideal.size()); i++) {
            idcg += ideal.get(i) / log2(i + 2);
        }
        List<T> top = distinct(ranked);
        double dcg = 0;
        for (int i = 0; i < Math.min(k, top.size()); i++) {
            dcg += grades.getOrDefault(top.get(i), 0) / log2(i + 2);
        }
        return dcg / idcg;
    }

    private static double log2(double x) {
        return Math.log(x) / Math.log(2);
    }
}
