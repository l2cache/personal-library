package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.knowledge.internal.ExtractionPlan.Part;
import com.personallibrary.knowledge.internal.ExtractionPlan.Skip;
import com.personallibrary.processing.BookIndex.PlacedChunk;

import org.junit.jupiter.api.Test;

class ExtractionPlanTest {

    private static final UUID S1 = UUID.randomUUID();
    private static final UUID S2 = UUID.randomUUID();

    private static PlacedChunk chunk(int ordinal, UUID section, String title, int chars) {
        return new PlacedChunk(UUID.randomUUID(), section, "CHAPTER", title, title, ordinal, ordinal * 100_000L,
                ordinal * 100_000L + chars, 1, 1, "x".repeat(chars), "h" + ordinal);
    }

    @Test
    void aSmallBookIsOnePartTitledAfterItsFirstSection() {
        List<Part> parts = ExtractionPlan.of(List.of(chunk(0, S1, "One", 800), chunk(1, S1, "One", 800)), 40);

        assertThat(parts).hasSize(1);
        assertThat(parts.get(0).title()).isEqualTo("One");
        assertThat(parts.get(0).read()).isTrue();
        assertThat(parts.get(0).firstChunkOrdinal()).isZero();
        assertThat(parts.get(0).lastChunkOrdinal()).isEqualTo(1);
    }

    @Test
    void aPartIsClosedAtASectionBoundaryOnceItIsHalfFullAndOtherwiseRunsOnToTheNextSection() {
        // 8,000 characters of the first section are more than half of a part: the second section starts a new one
        List<Part> halfFull = ExtractionPlan.of(List.of(chunk(0, S1, "One", 4_000), chunk(1, S1, "One", 4_000),
                chunk(2, S2, "Two", 4_000)), 40);
        assertThat(halfFull).extracting(Part::title).containsExactly("One", "Two");

        // 2,000 characters are not: the part holds both sections and is titled with both
        List<Part> thin = ExtractionPlan.of(List.of(chunk(0, S1, "One", 1_000), chunk(1, S1, "One", 1_000),
                chunk(2, S2, "Two", 4_000)), 40);
        assertThat(thin).singleElement().satisfies(p -> assertThat(p.title()).isEqualTo("One … Two"));
    }

    @Test
    void aPartIsNeverLongerThanTheLimitWhateverTheSections() {
        List<PlacedChunk> chunks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            chunks.add(chunk(i, S1, "One", 5_000));
        }

        List<Part> parts = ExtractionPlan.of(chunks, 40);

        assertThat(parts).allSatisfy(p -> assertThat(p.chars()).isLessThanOrEqualTo(KnowledgeRules.PART_CHARS));
        assertThat(parts.stream().mapToInt(Part::chars).sum()).isEqualTo(50_000);
    }

    @Test
    void aLongBookIsReadAtMostPartsSpreadEvenlyWithTheFirstAndLastIncludedAndTheRestAreSkipped() {
        List<PlacedChunk> chunks = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            chunks.add(chunk(i, S1, "One", 12_000)); // one part each
        }

        List<Part> parts = ExtractionPlan.of(chunks, 40);

        assertThat(parts).hasSize(100);
        List<Integer> read = parts.stream().filter(Part::read).map(Part::ordinal).toList();
        assertThat(read).hasSize(40).startsWith(0).endsWith(99);
        assertThat(parts.stream().filter(p -> p.skip() == Skip.OVER_LIMIT)).hasSize(60);
        // spread: no gap between two read parts is more than three times the average gap
        for (int i = 1; i < read.size(); i++) {
            assertThat(read.get(i) - read.get(i - 1)).isBetween(1, 4);
        }
    }

    @Test
    void aBookWithinTheLimitIsReadCompletelyAndTheLimitIsAParameter() {
        List<PlacedChunk> chunks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            chunks.add(chunk(i, S1, "One", 12_000));
        }

        assertThat(ExtractionPlan.of(chunks, KnowledgeProperties.DEFAULT_MAX_PARTS)).allMatch(Part::read).hasSize(50);
        assertThat(ExtractionPlan.of(chunks, 10).stream().filter(Part::read)).hasSize(10);
        assertThat(ExtractionPlan.of(chunks, 1).stream().filter(Part::read)).singleElement()
                .satisfies(p -> assertThat(p.ordinal()).isZero());
    }

    @Test
    void aPartWithTooLittleTextIsNotRead() {
        List<Part> parts = ExtractionPlan.of(List.of(chunk(0, S1, "One", 12_000), chunk(1, S2, "Two", 100)), 40);

        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).read()).isTrue();
        assertThat(parts.get(1).skip()).isEqualTo(Skip.TOO_SMALL);
    }

    @Test
    void aBookWithoutChunksHasNoPart() {
        assertThat(ExtractionPlan.of(List.of(), 40)).isEmpty();
    }
}
