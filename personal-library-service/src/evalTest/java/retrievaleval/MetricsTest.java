package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Every metric against hand-computed values: ties in grades, ideal ordering, empty relevant sets, duplicates, k beyond the list. */
class MetricsTest {

    private static double log2(double x) {
        return Math.log(x) / Math.log(2);
    }

    @Test
    void recallCountsRelevantPassagesAmongTheFirstK() {
        List<String> ranked = List.of("a", "b", "c", "d");
        Set<String> relevant = Set.of("b", "d", "x");

        assertThat(Metrics.recallAtK(ranked, relevant, 1)).isEqualTo(0.0);
        assertThat(Metrics.recallAtK(ranked, relevant, 2)).isCloseTo(1.0 / 3, within(1e-12));
        assertThat(Metrics.recallAtK(ranked, relevant, 4)).isCloseTo(2.0 / 3, within(1e-12));
    }

    @Test
    void kLargerThanTheListReadsTheWholeList() {
        assertThat(Metrics.recallAtK(List.of("a", "b"), Set.of("b"), 20)).isEqualTo(1.0);
        assertThat(Metrics.reciprocalRankAtK(List.of("a", "b"), Set.of("b"), 20)).isEqualTo(0.5);
        assertThat(Metrics.ndcgAtK(List.of("a"), Map.of("a", 2), 20)).isEqualTo(1.0);
    }

    @Test
    void anEmptyRelevantSetIsUndefinedNotZero() {
        assertThat(Metrics.recallAtK(List.of("a"), Set.of(), 10)).isNaN();
        assertThat(Metrics.reciprocalRankAtK(List.of("a"), Set.of(), 10)).isNaN();
        assertThat(Metrics.hitAt1(List.of("a"), Set.of())).isNaN();
        assertThat(Metrics.ndcgAtK(List.of("a"), Map.of("a", 0, "b", 0), 10)).isNaN();
        assertThat(Metrics.ndcgAtK(List.of("a"), Map.of(), 10)).isNaN();
    }

    @Test
    void anEmptyListScoresZeroWhenSomethingIsRelevant() {
        assertThat(Metrics.recallAtK(List.<String>of(), Set.of("a"), 10)).isEqualTo(0.0);
        assertThat(Metrics.reciprocalRankAtK(List.<String>of(), Set.of("a"), 10)).isEqualTo(0.0);
        assertThat(Metrics.hitAt1(List.<String>of(), Set.of("a"))).isEqualTo(0.0);
        assertThat(Metrics.ndcgAtK(List.<String>of(), Map.of("a", 2), 10)).isEqualTo(0.0);
    }

    @Test
    void aDuplicateCountsAtItsFirstPlaceOnly() {
        // distinct list is a, b: b is at rank 2, not 3
        assertThat(Metrics.reciprocalRankAtK(List.of("a", "a", "b"), Set.of("b"), 2)).isEqualTo(0.5);
        assertThat(Metrics.recallAtK(List.of("b", "b", "b"), Set.of("b", "c"), 10)).isEqualTo(0.5);
        assertThat(Metrics.ndcgAtK(List.of("a", "a", "b"), Map.of("a", 2, "b", 2), 10)).isEqualTo(1.0);
    }

    @Test
    void reciprocalRankIsOneOverThePlaceOfTheFirstRelevantWithinK() {
        List<String> ranked = List.of("x", "y", "r", "r2");
        assertThat(Metrics.reciprocalRankAtK(ranked, Set.of("r", "r2"), 10)).isCloseTo(1.0 / 3, within(1e-12));
        assertThat(Metrics.reciprocalRankAtK(ranked, Set.of("r"), 2)).isEqualTo(0.0);
    }

    @Test
    void hitAtOneLooksOnlyAtTheFirstPlace() {
        assertThat(Metrics.hitAt1(List.of("a", "b"), Set.of("a"))).isEqualTo(1.0);
        assertThat(Metrics.hitAt1(List.of("b", "a"), Set.of("a"))).isEqualTo(0.0);
    }

    @Test
    void gradedNdcgMatchesAHandComputedValue() {
        Map<String, Integer> grades = Map.of("a", 2, "b", 1, "c", 0, "d", 2);
        // ranking b, a, d, c: DCG = 1/log2(2) + 2/log2(3) + 2/log2(4) + 0; ideal 2, 2, 1: 2/log2(2) + 2/log2(3) + 1/log2(4)
        double dcg = 1 / log2(2) + 2 / log2(3) + 2 / log2(4);
        double idcg = 2 / log2(2) + 2 / log2(3) + 1 / log2(4);

        assertThat(Metrics.ndcgAtK(List.of("b", "a", "d", "c"), grades, 4)).isCloseTo(dcg / idcg, within(1e-12));
        assertThat(dcg / idcg).isCloseTo(0.867, within(0.001));
    }

    @Test
    void theIdealOrderingScoresOne() {
        Map<String, Integer> grades = Map.of("a", 2, "b", 1, "c", 0, "d", 2);
        assertThat(Metrics.ndcgAtK(List.of("a", "d", "b", "c"), grades, 10)).isEqualTo(1.0);
        // tied grades may come in either order
        assertThat(Metrics.ndcgAtK(List.of("d", "a", "b"), grades, 3)).isEqualTo(1.0);
    }

    @Test
    void ndcgCutsAtKAndTheIdealCutsToo() {
        Map<String, Integer> grades = Map.of("a", 2, "b", 2, "c", 2);
        // k = 2: ideal is 2 + 2/log2(3); a ranking with one relevant first and an unjudged passage second
        double expected = 2.0 / (2 + 2 / log2(3));
        assertThat(Metrics.ndcgAtK(List.of("a", "zzz", "b"), grades, 2)).isCloseTo(expected, within(1e-12));
    }

    @Test
    void anUnjudgedPassageHasNoGain() {
        Map<String, Integer> grades = Map.of("a", 1);
        assertThat(Metrics.ndcgAtK(List.of("unjudged", "a"), grades, 10)).isCloseTo((1 / log2(3)) / 1.0, within(1e-12));
    }
}
