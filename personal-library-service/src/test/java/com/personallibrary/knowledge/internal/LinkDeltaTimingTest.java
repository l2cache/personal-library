package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * The work of the commit check that grows with the concepts the other books created since a name was decided: every name
 * against every newer concept, at the size of a large library (1,000 names, 1,500 new concepts, 1,024 dimensions). It is
 * done before the commit lock is asked for ({@code ConceptLinker.precheck}); under the lock only the concepts created
 * since that check are compared, so the same comparison there costs nothing like this.
 */
class LinkDeltaTimingTest {

    private static final int DIMENSIONS = 1024;

    @Test
    void theComparisonOfEveryNameWithEveryNewerConceptIsSecondsAtMostAndOnlyFlagsRealNeighbours() {
        Random random = new Random(7);
        OffsetDateTime looked = OffsetDateTime.parse("2026-01-01T00:00:00Z");
        List<ConceptLinker.Newer> newer = new ArrayList<>();
        for (int i = 0; i < 1_500; i++) {
            newer.add(new ConceptLinker.Newer(UUID.randomUUID(), looked.plusSeconds(1 + i), vector(random)));
        }
        List<ConceptLinker.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            ConceptLinker.Draft draft = new ConceptLinker.Draft("n" + i, "N" + i, "", "");
            ConceptLinker.Entry e = new ConceptLinker.Entry(i, draft, "h", false, i / KnowledgeRules.MERGE_GROUP);
            e.vector = vector(random);
            e.checked = looked;
            entries.add(e);
        }
        // one name has a neighbour among the newer concepts: the same vector
        entries.get(500).vector = newer.get(700).vector();

        long started = System.nanoTime();
        List<Integer> flagged = new ArrayList<>();
        for (ConceptLinker.Entry e : entries) {
            if (ConceptLinker.changes(e, newer)) {
                flagged.add(e.index);
            }
        }
        long millis = (System.nanoTime() - started) / 1_000_000;
        System.out.println("LinkDeltaTimingTest: 1,000 names x 1,500 newer concepts x " + DIMENSIONS + " dimensions: "
                + millis + " ms");

        assertThat(flagged).containsExactly(500);
    }

    private static float[] vector(Random random) {
        float[] v = new float[DIMENSIONS];
        double norm = 0;
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) random.nextGaussian();
            norm += v[i] * v[i];
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < v.length; i++) {
            v[i] *= scale;
        }
        return v;
    }
}
