package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Random;

import org.junit.jupiter.api.Test;

/** Bootstrap, randomisation test, Holm, AUC, kappa and terciles: known answers, known effects, reproducibility. */
class StatsTest {

    private static final int RESAMPLES = 10_000;

    private static double[] uniform(int n, long seed) {
        Random random = new Random(seed);
        double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = random.nextDouble();
        }
        return x;
    }

    @Test
    void bootstrapOfAConstantIsThatConstant() {
        double[] x = new double[50];
        java.util.Arrays.fill(x, 0.4);
        Stats.Interval i = Stats.bootstrap(x, RESAMPLES, 1, 0.95);
        assertThat(i.mean()).isCloseTo(0.4, within(1e-12));
        assertThat(i.low()).isCloseTo(0.4, within(1e-12));
        assertThat(i.high()).isCloseTo(0.4, within(1e-12));
    }

    @Test
    void bootstrapIntervalContainsTheMeanAndHasTheSizeTheTheoryGives() {
        double[] x = uniform(400, 7);
        Stats.Interval i = Stats.bootstrap(x, RESAMPLES, 11, 0.95);
        double theory = 1.96 * Stats.sd(x) / Math.sqrt(x.length);
        assertThat(i.contains(i.mean())).isTrue();
        assertThat((i.high() - i.low()) / 2).isCloseTo(theory, within(theory * 0.15));
    }

    @Test
    void theFixedSeedReproducesAndAnotherSeedMoves() {
        double[] x = uniform(100, 3);
        Stats.Interval a = Stats.bootstrap(x, RESAMPLES, 42, 0.95);
        Stats.Interval b = Stats.bootstrap(x, RESAMPLES, 42, 0.95);
        Stats.Interval c = Stats.bootstrap(x, RESAMPLES, 43, 0.95);
        assertThat(b).isEqualTo(a);
        assertThat(c.low()).isNotEqualTo(a.low());
        Stats.Comparison p = Stats.compare(x, uniform(100, 4), RESAMPLES, RESAMPLES, 5, 0.95);
        assertThat(Stats.compare(x, uniform(100, 4), RESAMPLES, RESAMPLES, 5, 0.95)).isEqualTo(p);
    }

    @Test
    void aVariantBetterOnEveryQuestionHasAPValueNearZeroAndAnIntervalAboveZero() {
        double[] base = uniform(80, 1);
        double[] better = new double[base.length];
        for (int i = 0; i < base.length; i++) {
            better[i] = base[i] + 0.05 + 0.01 * (i % 5);
        }
        Stats.Comparison c = Stats.compare(better, base, RESAMPLES, RESAMPLES, 9, 0.95);
        assertThat(c.pValue()).isLessThanOrEqualTo(2.0 / (RESAMPLES + 1));
        assertThat(c.low()).isGreaterThan(0);
        assertThat(c.meanDifference()).isGreaterThan(0.05);
        assertThat(c.effectSize()).isGreaterThan(1);
    }

    @Test
    void anIdenticalVariantHasPOneAndAnIntervalThroughZero() {
        double[] base = uniform(80, 2);
        Stats.Comparison c = Stats.compare(base.clone(), base, RESAMPLES, RESAMPLES, 9, 0.95);
        assertThat(c.pValue()).isEqualTo(1.0);
        assertThat(c.low()).isEqualTo(0.0);
        assertThat(c.high()).isEqualTo(0.0);
        assertThat(c.effectSize()).isEqualTo(0.0);
    }

    @Test
    void aVariantThatDiffersOnlyByNoiseIsNotSignificant() {
        double[] base = uniform(200, 5);
        Random noise = new Random(6);
        double[] other = new double[base.length];
        for (int i = 0; i < base.length; i++) {
            other[i] = base[i] + (noise.nextBoolean() ? 0.05 : -0.05);
        }
        Stats.Comparison c = Stats.compare(other, base, RESAMPLES, RESAMPLES, 9, 0.95);
        assertThat(c.pValue()).isGreaterThan(0.05);
        assertThat(c.low()).isLessThanOrEqualTo(0.0).isLessThan(c.high());
        assertThat(c.high()).isGreaterThanOrEqualTo(0.0);
    }

    @Test
    void questionsWhereEitherValueIsUndefinedAreLeftOut() {
        double[] a = {1, 1, Double.NaN, 1};
        double[] b = {0, 0, 0, Double.NaN};
        Stats.Comparison c = Stats.compare(a, b, 1000, 1000, 1, 0.95);
        assertThat(c.n()).isEqualTo(2);
        assertThat(c.meanDifference()).isEqualTo(1.0);
    }

    @Test
    void holmAdjustsStepDownAndStaysMonotone() {
        double[] adjusted = Stats.holm(new double[] {0.01, 0.04, 0.03});
        assertThat(adjusted[0]).isCloseTo(0.03, within(1e-12));
        assertThat(adjusted[2]).isCloseTo(0.06, within(1e-12));
        assertThat(adjusted[1]).isCloseTo(0.06, within(1e-12));
        assertThat(Stats.holm(new double[] {0.6, 0.9})).containsExactly(1.0, 1.0);
        assertThat(Stats.holm(new double[] {0.5})[0]).isEqualTo(0.5);
    }

    @Test
    void aucHandComputedWithTies() {
        // positives {2, 3}, negatives {1, 3}: 2>1, 2<3, 3>1, 3=3 -> (1 + 0 + 1 + 0.5) / 4
        assertThat(Stats.auc(new double[] {2, 3}, new double[] {1, 3})).isEqualTo(0.625);
        assertThat(Stats.auc(new double[] {5, 6}, new double[] {1, 2})).isEqualTo(1.0);
        assertThat(Stats.auc(new double[] {1, 2}, new double[] {5, 6})).isEqualTo(0.0);
        assertThat(Stats.auc(new double[] {1, 1}, new double[] {1, 1})).isEqualTo(0.5);
        assertThat(Stats.auc(new double[] {}, new double[] {1})).isNaN();
    }

    @Test
    void aucIntervalIsAroundThePoint() {
        double[] positive = uniform(100, 8);
        double[] negative = java.util.Arrays.stream(uniform(60, 9)).map(v -> v * 0.8).toArray();
        Stats.Interval i = Stats.aucInterval(positive, negative, 2000, 3, 0.95);
        assertThat(i.mean()).isEqualTo(Stats.auc(positive, negative));
        assertThat(i.low()).isLessThan(i.mean());
        assertThat(i.high()).isGreaterThan(i.mean());
    }

    @Test
    void cohensKappaMatchesTheTextbookTable() {
        // 2x2 table [[20, 5], [10, 15]], n = 50: observed 0.7, expected 0.5, kappa 0.4
        int[] a = new int[50];
        int[] b = new int[50];
        int n = 0;
        for (int i = 0; i < 20; i++, n++) {
            a[n] = 0;
            b[n] = 0;
        }
        for (int i = 0; i < 5; i++, n++) {
            a[n] = 0;
            b[n] = 1;
        }
        for (int i = 0; i < 10; i++, n++) {
            a[n] = 1;
            b[n] = 0;
        }
        for (int i = 0; i < 15; i++, n++) {
            a[n] = 1;
            b[n] = 1;
        }
        assertThat(Stats.kappa(a, b, 2)).isCloseTo(0.4, within(1e-12));
        assertThat(Stats.kappa(a, a, 2)).isEqualTo(1.0);
    }

    @Test
    void kappaHandCasesIncludingTotalDisagreementAndOneLabel() {
        assertThat(Stats.kappa(new int[] {0, 1, 0, 1}, new int[] {1, 0, 1, 0}, 2)).isCloseTo(-1.0, within(1e-12));
        assertThat(Stats.kappa(new int[] {0, 0, 1, 1}, new int[] {0, 1, 0, 1}, 2)).isCloseTo(0.0, within(1e-12));
        assertThat(Stats.kappa(new int[] {2, 2}, new int[] {2, 2}, 3)).isEqualTo(1.0);
        assertThat(Stats.kappa(new int[] {}, new int[] {}, 3)).isNaN();
    }

    @Test
    void quadraticKappaCostsADistantDisagreementMoreThanANearOne() {
        int[] a = {0, 1, 2, 2};
        int[] b = {0, 1, 2, 1};
        assertThat(Stats.kappa(a, b, 3)).isCloseTo(0.4375 / 0.6875, within(1e-12));
        assertThat(Stats.quadraticKappa(a, b, 3)).isCloseTo(0.8, within(1e-12));
        int[] far = {0, 1, 2, 0};
        assertThat(Stats.quadraticKappa(a, far, 3)).isLessThan(Stats.quadraticKappa(a, b, 3));
    }

    @Test
    void tercilesSplitIntoThirdsAndNeverSplitEqualValues() {
        assertThat(Stats.terciles(new double[] {1, 2, 3, 4, 5, 6, 7, 8, 9})).containsExactly(0, 0, 0, 1, 1, 1, 2, 2, 2);
        assertThat(Stats.terciles(new double[] {5, 5, 5, 5, 5, 5})).containsOnly(0);
        assertThat(Stats.terciles(new double[] {9, 1, 5, 3, 7, 2})).hasSize(6);
    }

    @Test
    void quantileInterpolates() {
        assertThat(Stats.quantile(new double[] {1, 2, 3, 4}, 0.5)).isEqualTo(2.5);
        assertThat(Stats.quantile(new double[] {4, 1}, 0)).isEqualTo(1);
        assertThat(Stats.quantile(new double[] {}, 0.5)).isNaN();
    }
}
