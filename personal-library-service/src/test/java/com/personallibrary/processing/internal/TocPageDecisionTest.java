package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.TocLocation.Candidate;

import org.junit.jupiter.api.Test;

class TocPageDecisionTest {

    private static Candidate run(int from, int to) {
        return new Candidate(from, to, 0.8, 10, 1);
    }

    @Test
    void atMostSixCandidatePagesAreAskedInRankOrder() {
        assertThat(TocPageDecision.pagesToAsk(List.of(run(58, 62), run(3, 4)))).containsExactly(58, 59, 60, 61, 62, 3);
        assertThat(TocPageDecision.pagesToAsk(List.of(run(3, 3), run(58, 58)))).containsExactly(3, 58);
    }

    @Test
    void continuationsCountOnlyNextToAnAcceptedPage() {
        assertThat(TocPageDecision.accepted(Set.of(10), Set.of(11, 12, 20))).containsExactly(10, 11, 12);
        assertThat(TocPageDecision.accepted(Set.of(), Set.of(11))).isEmpty();
    }

    @Test
    void theRunIsTheFirstRankedCandidateWithAcceptedPages() {
        List<Candidate> ranked = List.of(run(3, 3), run(58, 59));
        Set<Integer> asked = Set.of(3, 58, 59);

        assertThat(TocPageDecision.run(ranked, asked, Set.of(58, 59))).hasValue(new PageRange(58, 59));
        assertThat(TocPageDecision.run(ranked, asked, Set.of(3, 58))).hasValue(new PageRange(3, 3));
        assertThat(TocPageDecision.run(ranked, asked, Set.of())).isEmpty();
    }

    @Test
    void aRunThatReachesTheLastAskedPageIsExtendedToTheEndOfItsCandidate() {
        List<Candidate> ranked = List.of(run(10, 18));
        Set<Integer> asked = Set.of(10, 11, 12, 13, 14, 15);

        assertThat(TocPageDecision.run(ranked, asked, Set.of(10, 11, 12, 13, 14, 15))).hasValue(new PageRange(10, 18));
        assertThat(TocPageDecision.run(ranked, asked, Set.of(10, 11, 12))).hasValue(new PageRange(10, 12));
    }
}
