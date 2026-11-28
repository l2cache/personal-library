package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;

import org.junit.jupiter.api.Test;

class EmbeddingPlannerTest {

    private static List<EmbeddingPlanner.ChunkRef> chunks(int n, int tokens) {
        List<EmbeddingPlanner.ChunkRef> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            list.add(new EmbeddingPlanner.ChunkRef(UUID.randomUUID(), tokens));
        }
        return list;
    }

    @Test
    void textsPerRequestFollowTheSmallerOfConfigurationAndVendor() {
        var config = new IndexingProperties(700, 900, 80, 0.15, 10, 1_000_000);
        var batches = EmbeddingPlanner.plan(chunks(25, 100), new EmbeddingGateway.Limits(4, 1_000_000, 8000), config);
        assertThat(batches).extracting(List::size).containsExactly(4, 4, 4, 4, 4, 4, 1);
        batches = EmbeddingPlanner.plan(chunks(25, 100), new EmbeddingGateway.Limits(1000, 1_000_000, 8000), config);
        assertThat(batches).extracting(List::size).containsExactly(10, 10, 5);
    }

    @Test
    void tokensPerRequestAreBoundedAndOrderIsKept() {
        var config = new IndexingProperties(700, 900, 80, 0.15, 64, 1000);
        List<EmbeddingPlanner.ChunkRef> in = chunks(20, 300);
        var batches = EmbeddingPlanner.plan(in, new EmbeddingGateway.Limits(1000, 320_000, 8000), config);
        assertThat(batches).allSatisfy(b -> assertThat(b.stream().mapToInt(EmbeddingPlanner.ChunkRef::tokens).sum())
                .isLessThanOrEqualTo(1000));
        assertThat(batches.stream().flatMap(List::stream).toList()).isEqualTo(in);
    }

    @Test
    void nothingToEmbedIsNoRequestAndAHugeChunkStillGoesOut() {
        var config = IndexingProperties.defaults();
        var limits = new EmbeddingGateway.Limits(1000, 320_000, 8000);
        assertThat(EmbeddingPlanner.plan(List.of(), limits, config)).isEmpty();
        assertThat(EmbeddingPlanner.plan(chunks(1, 90_000), limits, config)).hasSize(1);
    }
}
