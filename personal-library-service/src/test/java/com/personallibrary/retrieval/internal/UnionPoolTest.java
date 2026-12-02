package com.personallibrary.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;

import org.junit.jupiter.api.Test;

/** The candidate pool of a hybrid search: the union of the legs' best passages, ordered by cosine similarity. */
class UnionPoolTest {

    private static final UUID BOOK = UUID.randomUUID();

    private static Passage hit(UUID id, double score) {
        return new Passage(id, BOOK, UUID.randomUUID(), Kind.CHAPTER, "T", "T", "text", 0, 0, 10, 1, 1, null, null, 0,
                score, null, null, 1);
    }

    private static UUID id(int n) {
        return UUID.fromString("00000000-0000-0000-0000-0000000000" + String.format("%02d", n));
    }

    @Test
    void aPassageOnlyTheFullTextLegFoundTakesItsPlaceByItsOwnSimilarity() {
        List<Passage> vector = List.of(hit(id(1), 0.9), hit(id(2), 0.6), hit(id(3), 0.3));
        List<Passage> text = List.of(hit(id(9), 12.0), hit(id(2), 8.0)); // ts_rank_cd scores, not comparable with cosines

        List<Passage> pool = UnionPool.merge(vector, text, Map.of(id(9), 0.7), 60);

        assertThat(pool).extracting(Passage::chunkId).containsExactly(id(1), id(9), id(2), id(3));
        assertThat(pool).extracting(Passage::score).containsExactly(0.9, 0.7, 0.6, 0.3);
        assertThat(pool.get(1).vectorRank()).as("not in the vector leg").isNull();
        assertThat(pool.get(1).textRank()).isEqualTo(1);
        assertThat(pool.get(2).vectorRank()).isEqualTo(2);
        assertThat(pool.get(2).textRank()).as("in both legs: counted once, both ranks kept").isEqualTo(2);
        assertThat(pool.get(0).textRank()).isNull();
    }

    @Test
    void theLegsGatherAndDoNotOutvoteEachOther() {
        // a passage first in the full-text leg and nowhere near in the vector leg does not outrank the vector leg's best
        List<Passage> vector = List.of(hit(id(1), 0.8), hit(id(2), 0.7));
        List<Passage> text = List.of(hit(id(9), 50.0));

        List<Passage> pool = UnionPool.merge(vector, text, Map.of(id(9), 0.1), 60);

        assertThat(pool).extracting(Passage::chunkId).containsExactly(id(1), id(2), id(9));
    }

    @Test
    void equalSimilaritiesKeepTheVectorLegOrderAndThenTheFullTextOrder() {
        List<Passage> vector = List.of(hit(id(1), 0.5), hit(id(2), 0.5));
        List<Passage> text = List.of(hit(id(8), 3.0), hit(id(9), 2.0));

        List<Passage> pool = UnionPool.merge(vector, text, Map.of(id(8), 0.5, id(9), 0.5), 60);

        assertThat(pool).extracting(Passage::chunkId).containsExactly(id(1), id(2), id(8), id(9));
    }

    @Test
    void thePoolIsCutToItsSizeKeepingTheMostSimilar() {
        List<Passage> vector = List.of(hit(id(1), 0.9), hit(id(2), 0.8), hit(id(3), 0.4));
        List<Passage> text = List.of(hit(id(9), 1.0));

        assertThat(UnionPool.merge(vector, text, Map.of(id(9), 0.6), 3)).extracting(Passage::chunkId)
                .containsExactly(id(1), id(2), id(9));
    }

    @Test
    void aPassageWithoutASimilarityComesLastWithTheLowestPossibleOne() {
        List<Passage> pool = UnionPool.merge(List.of(hit(id(1), -0.2)), List.of(hit(id(9), 1.0)), Map.of(), 60);

        assertThat(pool).extracting(Passage::chunkId).containsExactly(id(1), id(9));
        assertThat(pool.get(1).score()).isEqualTo(-1.0);
    }

    @Test
    void emptyLegsGiveAnEmptyPoolAndOneLegAloneIsThatLeg() {
        assertThat(UnionPool.merge(List.of(), List.of(), Map.of(), 60)).isEmpty();
        assertThat(UnionPool.merge(List.of(hit(id(1), 0.5)), List.of(), Map.of(), 60)).extracting(Passage::chunkId)
                .containsExactly(id(1));
        assertThat(UnionPool.merge(List.of(), List.of(hit(id(9), 5.0)), Map.of(id(9), 0.4), 60))
                .extracting(Passage::chunkId, Passage::score).containsExactly(org.assertj.core.groups.Tuple.tuple(id(9), 0.4));
    }

    @Test
    void thePoolSizeIsSharedBetweenTheLegsInTheConfiguredProportion() {
        PoolProperties pool = PoolProperties.defaults();

        assertThat(pool.vectorShare(60)).isEqualTo(40);
        assertThat(pool.textShare(60)).isEqualTo(20);
        assertThat(pool.vectorShare(120)).isEqualTo(80);
        assertThat(pool.textShare(120)).isEqualTo(40);
        assertThat(pool.vectorShare(10)).isEqualTo(7);
        assertThat(pool.textShare(10)).isEqualTo(3);
        assertThat(pool.vectorShare(2)).isEqualTo(1);
        assertThat(pool.textShare(2)).isEqualTo(1);
        assertThat(new PoolProperties(30, 30).vectorShare(60)).isEqualTo(30);
    }
}
