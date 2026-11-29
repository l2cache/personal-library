package com.personallibrary.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;

import org.junit.jupiter.api.Test;

class DiversifierTest {

    private static final UUID BIG = UUID.randomUUID();
    private static final UUID SMALL = UUID.randomUUID();
    private static final UUID THIRD = UUID.randomUUID();

    private static Passage p(UUID book, int ordinal, double score) {
        return new Passage(UUID.randomUUID(), book, UUID.randomUUID(), Kind.CHAPTER, "T", "T", "text", 0, 0, 10, 1, 1,
                null, null, ordinal, score, null, null);
    }

    /** The big book fills the pool; the others have a few weaker passages. */
    private List<Passage> pool() {
        List<Passage> pool = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            pool.add(p(BIG, i, 1.0 - i * 0.01));
        }
        pool.add(p(SMALL, 0, 0.5));
        pool.add(p(SMALL, 1, 0.4));
        pool.add(p(THIRD, 0, 0.3));
        pool.sort((a, b) -> Double.compare(b.score(), a.score()));
        return pool;
    }

    private static long count(List<Passage> passages, UUID book) {
        return passages.stream().filter(x -> x.bookId().equals(book)).count();
    }

    @Test
    void everyBookGetsItsGuaranteedPlacesBeforeTheRestIsFilledByScore() {
        List<Passage> selected = Diversifier.select(pool(), 10, 2, 5);

        // 2 + 2 + 1 guaranteed, the big book is then filled up to its cap of 5; nothing else is left in the pool
        assertThat(selected).hasSize(8);
        assertThat(count(selected, SMALL)).isEqualTo(2);
        assertThat(count(selected, THIRD)).isEqualTo(1);
        assertThat(count(selected, BIG)).isEqualTo(5);
    }

    @Test
    void noBookExceedsTheCapAndTheRoundsComeFirst() {
        List<Passage> selected = Diversifier.select(pool(), 10, 1, 4);

        // round 1: the best passage of each book in the order of their best passage
        assertThat(selected.stream().limit(3).map(Passage::bookId).collect(Collectors.toList()))
                .containsExactly(BIG, SMALL, THIRD);
        assertThat(count(selected, BIG)).isLessThanOrEqualTo(4);
        assertThat(count(selected, SMALL)).isEqualTo(2);
    }

    @Test
    void withoutGuaranteesTheBestScoresWin() {
        List<Passage> selected = Diversifier.select(pool(), 5, 0, 5);
        assertThat(selected).extracting(Passage::bookId).containsOnly(BIG);
    }

    @Test
    void theLimitIsRespectedEvenWhenTheGuaranteesDoNotFit() {
        List<Passage> selected = Diversifier.select(pool(), 2, 2, 2);
        assertThat(selected).hasSize(2);
        assertThat(selected.get(0).bookId()).isEqualTo(BIG);
        assertThat(selected.get(1).bookId()).isEqualTo(SMALL);
    }

    @Test
    void aPoolSmallerThanTheLimitIsReturnedWhole() {
        assertThat(Diversifier.select(pool().subList(0, 3), 10, 2, 5)).hasSize(3);
    }
}
