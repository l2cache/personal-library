package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.RrfFusion;

import org.junit.jupiter.api.Test;

/** Reciprocal rank fusion with a third leg, the max-over-questions mapping and ties. */
class FusionTest {

    private static final UUID X = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID Y = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID Z = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID W = UUID.fromString("00000000-0000-0000-0000-00000000000d");

    private static List<Fusion.Ranked> leg(UUID... ids) {
        List<Fusion.Ranked> list = new ArrayList<>();
        for (UUID id : ids) {
            list.add(new Fusion.Ranked(id, 0));
        }
        return list;
    }

    private static Passage passage(UUID id) {
        return new Passage(id, UUID.randomUUID(), UUID.randomUUID(), Kind.CHAPTER, "t", "t", "text", 0, 0, 1, 1, 1, null, null,
                0, 0, null, null, 1);
    }

    @Test
    void threeLegsAddTheirReciprocalRanks() {
        // x: A1 + B2; y: A2 + B1 + C2; z: A3 + C1
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(leg(X, Y, Z), leg(Y, X), leg(Z, Y)), 60, 10);

        assertThat(fused).extracting(Fusion.Ranked::chunkId).containsExactly(Y, X, Z);
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 62 + 1.0 / 61 + 1.0 / 62, within(1e-12));
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 61 + 1.0 / 62, within(1e-12));
        assertThat(fused.get(2).score()).isCloseTo(1.0 / 63 + 1.0 / 61, within(1e-12));
    }

    @Test
    void withTwoLegsItIsTheProductionFusion() {
        List<Fusion.Ranked> vector = leg(X, Y, Z);
        List<Fusion.Ranked> text = leg(W, Y, X);
        List<UUID> mine = Fusion.rrf(List.of(vector, text), 60, 10).stream().map(Fusion.Ranked::chunkId).toList();

        List<Passage> production = RrfFusion.fuse(vector.stream().map(r -> passage(r.chunkId())).toList(),
                text.stream().map(r -> passage(r.chunkId())).toList(), 1.0, 1.0, 60, 10);

        assertThat(mine).isEqualTo(production.stream().map(Passage::chunkId).toList());
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(vector, text), 60, 10);
        for (int i = 0; i < fused.size(); i++) {
            assertThat(fused.get(i).score()).isCloseTo(production.get(i).score(), within(1e-12));
        }
    }

    @Test
    void tiesKeepTheOrderOfFirstAppearanceLegByLeg() {
        // a and b each have rank 1 in one leg: the same score; the first leg's passage comes first
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(leg(X), leg(Y), leg(Z)), 60, 10);
        assertThat(fused).extracting(Fusion.Ranked::chunkId).containsExactly(X, Y, Z);
        assertThat(fused.get(0).score()).isEqualTo(fused.get(2).score());
    }

    @Test
    void aPassageTwiceInOneLegCountsOnceAtItsFirstPlace() {
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(leg(X, X, Y)), 60, 10);
        assertThat(fused).extracting(Fusion.Ranked::chunkId).containsExactly(X, Y);
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 62, within(1e-12));
    }

    @Test
    void weightsAndTheLimitApply() {
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(leg(X), leg(Y)), new double[] {1, 3}, 60, 1);
        assertThat(fused).extracting(Fusion.Ranked::chunkId).containsExactly(Y);
        assertThat(Fusion.rrf(List.of(), 60, 5)).isEmpty();
    }

    @Test
    void aPassageIsAsCloseAsItsClosestQuestion() {
        List<Fusion.QuestionHit> hits = List.of(new Fusion.QuestionHit(X, "x#0", 0.80), new Fusion.QuestionHit(Y, "y#0", 0.90),
                new Fusion.QuestionHit(X, "x#1", 0.95), new Fusion.QuestionHit(X, "x#2", 0.10), new Fusion.QuestionHit(Z, "z#0", 0.90));

        List<Fusion.Ranked> ranked = Fusion.maxPerPassage(hits, 10);

        assertThat(ranked).extracting(Fusion.Ranked::chunkId).containsExactly(X, Y, Z); // y and z tie at 0.90: hit order
        assertThat(ranked.get(0).score()).isEqualTo(0.95);
        assertThat(Fusion.maxPerPassage(hits, 2)).hasSize(2);
        assertThat(Fusion.maxPerPassage(List.of(), 5)).isEmpty();
    }

    @Test
    void theQuestionLegFusesLikeAnyOtherLeg() {
        List<Fusion.Ranked> questions = Fusion.maxPerPassage(List.of(new Fusion.QuestionHit(Z, "z#0", 0.9),
                new Fusion.QuestionHit(X, "x#0", 0.5)), 10);
        List<Fusion.Ranked> fused = Fusion.rrf(List.of(leg(X, Y), leg(X, Y), questions), 60, 10);
        // x: 1/61 + 1/61 + 1/62; z: only the question leg at rank 1
        assertThat(fused.get(0).chunkId()).isEqualTo(X);
        assertThat(fused).extracting(Fusion.Ranked::chunkId).contains(Z);
    }
}
