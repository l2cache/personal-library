package com.personallibrary.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.RetrievalSettings.SearchMode;

import org.junit.jupiter.api.Test;

/**
 * The evidence floor of the guaranteed per-book places, before and after recommendation R2 replaced the reciprocal rank
 * fusion by the candidate pool. {@link #before} is the former rule (a fused score of at least 0.3 times the best fused
 * score, equal-weight reciprocal rank fusion, k 60); {@link DefaultPassageRetriever#evidence} is the rule now (a cosine
 * similarity of at least 0.05 times the best similarity). The cases are the shapes the measured library produced.
 */
class EvidenceFloorTest {

    private static final double FLOOR = RetrievalSettings.defaults().perBookFloor();

    private static Passage passage(double cosine) {
        return new Passage(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Kind.CHAPTER, "T", "T", "text", 0, 0, 10,
                1, 1, null, null, 0, cosine, null, null, 1);
    }

    /** What the rule used to be: the passage's reciprocal rank score against the best one, 0.3. */
    private static boolean before(Integer vectorRank, Integer textRank, Integer bestVectorRank, Integer bestTextRank) {
        double score = rrf(vectorRank) + rrf(textRank);
        double best = rrf(bestVectorRank) + rrf(bestTextRank);
        return score >= best * 0.3;
    }

    private static double rrf(Integer rank) {
        return rank == null ? 0 : 1.0 / (60 + rank);
    }

    private static boolean after(double cosine, double bestCosine) {
        List<Passage> pool = List.of(passage(bestCosine), passage(cosine));
        return DefaultPassageRetriever.evidence(pool, SearchMode.HYBRID, FLOOR).test(pool.get(1));
    }

    @Test
    void theDefaultFloorIsAFractionOfTheBestSimilarityMeasuredToKeepAsMuchAsTheFusedFloorDid() {
        assertThat(FLOOR).isEqualTo(0.05);
    }

    @Test
    void aRelatedPassageOfAWeakerBookQualifiesBeforeAndAfter() {
        // the best passage: cosine 0.62, rank 1 in both legs; the other book's best: cosine 0.31, vector rank 12
        assertThat(before(12, null, 1, 1)).isTrue();
        assertThat(after(0.31, 0.62)).isTrue();
    }

    @Test
    void aDeepVectorHitStillQualifiesAsItDidWhenItHeldAPlaceInTheLegs() {
        // vector rank 45 of 60: before 1/105 against the best 2/61 (0.29 of it, just below the 0.3 floor, an accident of the rank);
        // after: cosine 0.40 against 0.62 qualifies, as any passage that is a real neighbour of the query does
        assertThat(before(45, null, 1, 1)).isFalse();
        assertThat(after(0.40, 0.62)).isTrue();
    }

    @Test
    void aKeywordOnlyPassageThatIsFarFromTheQueryInMeaningNoLongerQualifies() {
        // found by the full-text leg at rank 3 only (before: 1/63 against 2/61, 0.48 of the best: qualified whatever it
        // meant); its cosine is 0.02, which is nothing next to 0.62: a word in common is not evidence on its own
        assertThat(before(null, 3, 1, 1)).isTrue();
        assertThat(after(0.02, 0.62)).isFalse();
    }

    @Test
    void aKeywordOnlyPassageThatIsAlsoCloseInMeaningQualifies() {
        assertThat(before(null, 3, 1, 1)).isTrue();
        assertThat(after(0.35, 0.62)).isTrue();
    }

    @Test
    void whenNothingInTheLibraryIsCloseTheFloorIsStillRelativeAsItWasBefore() {
        // best cosine 0.12 (nothing near the query): the ratio cannot say so, neither before (ranks only) nor after;
        // that a question has no answer in the library is decided by the relevance filter, the strict mode and the claim check
        assertThat(after(0.10, 0.12)).isTrue();
        assertThat(before(5, null, 1, null)).isTrue();
    }

    @Test
    void withoutAPositiveBestSimilarityEveryPassageQualifies() {
        List<Passage> pool = List.of(passage(-0.1), passage(-0.3));
        Predicate<Passage> evidence = DefaultPassageRetriever.evidence(pool, SearchMode.HYBRID, FLOOR);
        assertThat(pool).allMatch(evidence);
    }

    @Test
    void theFloorDoesNotDependOnWhetherTheRerankerRan() {
        // the retriever evaluates the floor on the pool before the reranker: the same list gives the same answer
        List<Passage> pool = new ArrayList<>(List.of(passage(0.6), passage(0.5), passage(0.01)));
        Predicate<Passage> evidence = DefaultPassageRetriever.evidence(pool, SearchMode.HYBRID, FLOOR);
        assertThat(pool.stream().map(evidence::test)).containsExactly(true, true, false);
    }

    @Test
    void thePoolDecidesInTheSingleLegModes() {
        List<Passage> pool = List.of(passage(0.6), passage(0.001));
        assertThat(pool).allMatch(DefaultPassageRetriever.evidence(pool, SearchMode.VECTOR, FLOOR));
        assertThat(pool).allMatch(DefaultPassageRetriever.evidence(pool, SearchMode.FULL_TEXT, FLOOR));
    }
}
