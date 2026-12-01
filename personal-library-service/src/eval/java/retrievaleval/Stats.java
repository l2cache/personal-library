package retrievaleval;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * The statistics of the report. Everything random takes a seed and is reproducible; everything works on per-question
 * values, so the question is the unit that is resampled or flipped.
 */
final class Stats {

    /** A mean with a percentile bootstrap interval. */
    record Interval(double mean, double low, double high, int n) {
        boolean contains(double x) {
            return low <= x && x <= high;
        }
    }

    /**
     * A paired comparison of a variant with the baseline on the same questions.
     *
     * @param meanDifference mean of (variant - baseline)
     * @param pValue         two-sided sign-flip randomisation test of the mean difference (never below 1 / (permutations + 1))
     * @param effectSize     Cohen's d for paired data: the mean difference over the standard deviation of the differences
     *                       (0 when all differences are 0)
     */
    record Comparison(double meanDifference, double low, double high, double pValue, double effectSize, int n) {
    }

    private Stats() {
    }

    static double mean(double[] x) {
        if (x.length == 0) {
            return Double.NaN;
        }
        double sum = 0;
        for (double v : x) {
            sum += v;
        }
        return sum / x.length;
    }

    static double sd(double[] x) {
        if (x.length < 2) {
            return 0;
        }
        double m = mean(x);
        double sum = 0;
        for (double v : x) {
            sum += (v - m) * (v - m);
        }
        return Math.sqrt(sum / (x.length - 1));
    }

    /** Linear-interpolated quantile of unsorted values, q in [0, 1]. */
    static double quantile(double[] values, double q) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return quantileSorted(sorted, q);
    }

    private static double quantileSorted(double[] sorted, double q) {
        double position = q * (sorted.length - 1);
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        return sorted[lower] + (sorted[upper] - sorted[lower]) * (position - lower);
    }

    /** Values without NaN (a question for which the metric is undefined). */
    static double[] defined(double[] x) {
        return Arrays.stream(x).filter(v -> !Double.isNaN(v)).toArray();
    }

    /** Percentile bootstrap of the mean over the questions: {@code resamples} resamples of the same size, seed fixed. */
    static Interval bootstrap(double[] values, int resamples, long seed, double confidence) {
        double[] x = defined(values);
        if (x.length == 0) {
            return new Interval(Double.NaN, Double.NaN, Double.NaN, 0);
        }
        double[] means = new double[resamples];
        SplittableRandom random = new SplittableRandom(seed);
        for (int b = 0; b < resamples; b++) {
            double sum = 0;
            for (int i = 0; i < x.length; i++) {
                sum += x[random.nextInt(x.length)];
            }
            means[b] = sum / x.length;
        }
        Arrays.sort(means);
        double alpha = (1 - confidence) / 2;
        return new Interval(mean(x), quantileSorted(means, alpha), quantileSorted(means, 1 - alpha), x.length);
    }

    /**
     * Paired comparison: the bootstrap interval of the mean difference (questions resampled in pairs) and a sign-flip
     * randomisation test (under "no difference" the sign of each question's difference is arbitrary). Questions where
     * either value is undefined are left out.
     */
    static Comparison compare(double[] variant, double[] baseline, int resamples, int permutations, long seed,
            double confidence) {
        if (variant.length != baseline.length) {
            throw new IllegalArgumentException("Paired values need the same questions");
        }
        double[] d = new double[variant.length];
        int n = 0;
        for (int i = 0; i < variant.length; i++) {
            if (!Double.isNaN(variant[i]) && !Double.isNaN(baseline[i])) {
                d[n++] = variant[i] - baseline[i];
            }
        }
        d = Arrays.copyOf(d, n);
        if (n == 0) {
            return new Comparison(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0);
        }
        Interval interval = bootstrap(d, resamples, seed, confidence);
        double observed = Math.abs(mean(d));
        SplittableRandom random = new SplittableRandom(seed ^ 0x5DEECE66DL);
        int atLeast = 0;
        for (int p = 0; p < permutations; p++) {
            double sum = 0;
            for (int i = 0; i < n; i++) {
                sum += random.nextBoolean() ? d[i] : -d[i];
            }
            if (Math.abs(sum / n) >= observed - 1e-12) {
                atLeast++;
            }
        }
        double p = (atLeast + 1.0) / (permutations + 1.0);
        double sd = sd(d);
        double effect = sd == 0 ? 0 : mean(d) / sd;
        return new Comparison(mean(d), interval.low(), interval.high(), Math.min(1.0, p), effect, n);
    }

    /** Holm's step-down adjustment: adjusted p-values in the order given, each at most 1, never below an earlier one. */
    static double[] holm(double[] p) {
        int m = p.length;
        Integer[] order = new Integer[m];
        for (int i = 0; i < m; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(p[a], p[b]));
        double[] adjusted = new double[m];
        double running = 0;
        for (int rank = 0; rank < m; rank++) {
            double value = Math.min(1.0, (m - rank) * p[order[rank]]);
            running = Math.max(running, value);
            adjusted[order[rank]] = running;
        }
        return adjusted;
    }

    /** Area under the ROC curve of "a higher value means positive": P(positive > negative) + half of the ties. */
    static double auc(double[] positive, double[] negative) {
        if (positive.length == 0 || negative.length == 0) {
            return Double.NaN;
        }
        double[] sorted = negative.clone();
        Arrays.sort(sorted);
        double wins = 0;
        for (double p : positive) {
            int below = lowerBound(sorted, p);
            int notAbove = lowerBound(sorted, Math.nextUp(p));
            wins += below + 0.5 * (notAbove - below);
        }
        return wins / ((double) positive.length * negative.length);
    }

    /** Index of the first element that is not below {@code value}. */
    private static int lowerBound(double[] sorted, double value) {
        int low = 0;
        int high = sorted.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (sorted[mid] < value) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /** AUC with a bootstrap interval; the positives and the negatives are resampled each within its own class. */
    static Interval aucInterval(double[] positive, double[] negative, int resamples, long seed, double confidence) {
        double point = auc(positive, negative);
        if (Double.isNaN(point)) {
            return new Interval(Double.NaN, Double.NaN, Double.NaN, 0);
        }
        SplittableRandom random = new SplittableRandom(seed);
        double[] values = new double[resamples];
        for (int b = 0; b < resamples; b++) {
            double[] p = new double[positive.length];
            double[] n = new double[negative.length];
            for (int i = 0; i < p.length; i++) {
                p[i] = positive[random.nextInt(p.length)];
            }
            for (int i = 0; i < n.length; i++) {
                n[i] = negative[random.nextInt(n.length)];
            }
            values[b] = auc(p, n);
        }
        Arrays.sort(values);
        double alpha = (1 - confidence) / 2;
        return new Interval(point, quantileSorted(values, alpha), quantileSorted(values, 1 - alpha),
                positive.length + negative.length);
    }

    /** Cohen's kappa of two raters over labels 0..categories-1 (agreement beyond chance). NaN without items. */
    static double kappa(int[] a, int[] b, int categories) {
        return weightedKappa(a, b, categories, false);
    }

    /** Quadratic-weighted kappa: a disagreement of two grades costs four times that of one grade. */
    static double quadraticKappa(int[] a, int[] b, int categories) {
        return weightedKappa(a, b, categories, true);
    }

    private static double weightedKappa(int[] a, int[] b, int categories, boolean quadratic) {
        int n = a.length;
        if (n == 0 || n != b.length) {
            return Double.NaN;
        }
        double[][] observed = new double[categories][categories];
        double[] rowA = new double[categories];
        double[] colB = new double[categories];
        for (int i = 0; i < n; i++) {
            observed[a[i]][b[i]]++;
            rowA[a[i]]++;
            colB[b[i]]++;
        }
        double disagreementObserved = 0;
        double disagreementExpected = 0;
        for (int i = 0; i < categories; i++) {
            for (int j = 0; j < categories; j++) {
                double weight = quadratic ? Math.pow(i - j, 2) : (i == j ? 0 : 1);
                disagreementObserved += weight * observed[i][j] / n;
                disagreementExpected += weight * (rowA[i] / n) * (colB[j] / n);
            }
        }
        if (disagreementExpected == 0) {
            return disagreementObserved == 0 ? 1.0 : 0.0; // both raters used one label only: perfect, undefined by formula
        }
        return 1 - disagreementObserved / disagreementExpected;
    }

    /**
     * Tercile of each value (0 lowest third, 2 highest) by the 1/3 and 2/3 quantiles of the values; a value equal to a
     * cut point goes to the lower tercile, so equal values are never split.
     */
    static int[] terciles(double[] values) {
        double low = quantile(values, 1.0 / 3);
        double high = quantile(values, 2.0 / 3);
        int[] result = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = values[i] <= low ? 0 : values[i] <= high ? 1 : 2;
        }
        return result;
    }
}
