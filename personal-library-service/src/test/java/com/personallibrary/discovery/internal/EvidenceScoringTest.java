package com.personallibrary.discovery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The arithmetic of the ranking: bounded to 0..1, best passage first, concepts add a bounded share. */
class EvidenceScoringTest {

    @Test
    void aBooksPassageScoreIsItsBestPassageAndLessTheNextTwo() {
        assertThat(Evidence.passageScore(List.of())).isZero();
        assertThat(Evidence.passageScore(List.of(0.9))).isCloseTo(0.63, within(1e-9));
        assertThat(Evidence.passageScore(List.of(0.9, 0.8, 0.6))).isCloseTo(0.63 + 0.3 * 0.7, within(1e-9));
        assertThat(Evidence.passageScore(List.of(1.0, 1.0, 1.0))).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void aScoreCountsAsAShareOfTheBestScoreOfItsOwnSearch() {
        // the same passage score means different things in a reranked search (0.4 of 0.9) and an unreranked one (0.4 of 0.4)
        assertThat(Evidence.share(0.4, 0.9)).isCloseTo(0.4 / 0.9, within(1e-9));
        assertThat(Evidence.share(0.4, 0.4)).isEqualTo(1.0);
        assertThat(Evidence.share(0.5, 0.4)).isEqualTo(1.0);
        assertThat(Evidence.share(0.3, 0)).isZero();
        assertThat(Evidence.share(-0.1, 0.5)).isZero();
    }

    @Test
    void moreMentionsOfAConceptScoreHigherUpToFullCoverage() {
        double one = Evidence.conceptScore(1.0, 1);
        double five = Evidence.conceptScore(1.0, 5);
        double full = Evidence.conceptScore(1.0, Evidence.FULL_COVERAGE_MENTIONS);
        assertThat(one).isLessThan(five);
        assertThat(five).isLessThan(full);
        assertThat(full).isCloseTo(1.0, within(1e-9));
        assertThat(Evidence.conceptScore(1.0, 1000)).isEqualTo(1.0);
        assertThat(Evidence.conceptScore(0.5, 1000)).isEqualTo(0.5);
    }

    @Test
    void theCombinedScoreStaysBetweenZeroAndOne() {
        assertThat(Evidence.combine(0, 0)).isZero();
        assertThat(Evidence.combine(1, 1)).isCloseTo(1.0, within(1e-9));
        assertThat(Evidence.combine(1, 0)).isCloseTo(0.7, within(1e-9));
        assertThat(Evidence.combine(0, 1)).isCloseTo(0.3, within(1e-9));
    }

    @Test
    void booksAreSearchedInGroupsThatAScopeCanName() {
        List<java.util.UUID> books = java.util.stream.IntStream.range(0, 450).mapToObj(i -> java.util.UUID.randomUUID()).toList();
        List<List<java.util.UUID>> batches = Evidence.batches(books);
        assertThat(batches).extracting(List::size).containsExactly(200, 200, 50);
        assertThat(batches.stream().flatMap(List::stream)).containsExactlyElementsOf(books);
        assertThat(Evidence.batches(List.of())).isEmpty();
    }
}
