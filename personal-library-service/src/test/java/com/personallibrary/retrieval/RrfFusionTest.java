package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;

import org.junit.jupiter.api.Test;

class RrfFusionTest {

    static Passage passage(UUID id) {
        return new Passage(id, UUID.randomUUID(), UUID.randomUUID(), Kind.CHAPTER, "T", "T", "text", 0, 0, 10, 1, 1,
                null, null, 0, 0.5, null, null, 1);
    }

    @Test
    void aPassageInBothLegsOutranksOneInOneLeg() {
        Passage a = passage(UUID.randomUUID());
        Passage b = passage(UUID.randomUUID());
        Passage c = passage(UUID.randomUUID());

        List<Passage> fused = RrfFusion.fuse(List.of(a, b), List.of(c, b), 1, 1, 60, 10);

        assertThat(fused.get(0).chunkId()).isEqualTo(b.chunkId());
        assertThat(fused.get(0).vectorRank()).isEqualTo(2);
        assertThat(fused.get(0).textRank()).isEqualTo(2);
        assertThat(fused.get(0).score()).isEqualTo(2.0 / 62);
    }

    @Test
    void weightsMoveTheBalanceBetweenTheLegs() {
        Passage a = passage(UUID.randomUUID());
        Passage c = passage(UUID.randomUUID());

        assertThat(RrfFusion.fuse(List.of(a), List.of(c), 1, 3, 60, 10).get(0).chunkId()).isEqualTo(c.chunkId());
        assertThat(RrfFusion.fuse(List.of(a), List.of(c), 3, 1, 60, 10).get(0).chunkId()).isEqualTo(a.chunkId());
        assertThat(RrfFusion.fuse(List.of(a), List.of(c), 1, 0, 60, 10)).extracting(Passage::chunkId)
                .containsExactly(a.chunkId(), c.chunkId());
    }

    @Test
    void theLimitCutsTheList() {
        List<Passage> hits = java.util.stream.IntStream.range(0, 20).mapToObj(i -> passage(UUID.randomUUID())).toList();
        assertThat(RrfFusion.fuse(hits, List.of(), 1, 1, 60, 5)).hasSize(5);
    }

    @Test
    void aSmallerKFavoursTheTopOfEachLeg() {
        Passage a = passage(UUID.randomUUID());
        Passage b = passage(UUID.randomUUID());
        List<Passage> sharp = RrfFusion.fuse(List.of(a), List.of(b, a), 1, 1, 1, 10);
        List<Passage> flat = RrfFusion.fuse(List.of(a), List.of(b, a), 1, 1, 1000, 10);
        assertThat(sharp.get(0).chunkId()).isEqualTo(a.chunkId());
        assertThat(flat.get(0).chunkId()).isEqualTo(a.chunkId());
        assertThat(sharp.get(0).score() - sharp.get(1).score()).isGreaterThan(flat.get(0).score() - flat.get(1).score());
    }
}
