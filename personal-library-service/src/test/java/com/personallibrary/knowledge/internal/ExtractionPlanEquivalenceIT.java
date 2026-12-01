package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.BookIndex.SizedChunk;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The plan made from the outline and the lengths computed in the database is the plan the full text gave: the same
 * parts and input hashes, for chunk text with characters outside the Basic Multilingual Plane (emoji, CJK extension B)
 * and with an overlap, which {@code String.length()} counts in UTF-16 units. A book's stored answers depend on it.
 */
class ExtractionPlanEquivalenceIT extends AbstractKnowledgeIT {

    @Autowired
    BookIndex index;

    @Test
    void theLengthOfAChunkWithoutItsTextIsTheJavaLengthOfItsTextAndThePlansAreEqual() throws Exception {
        String[] a = new String[10];
        String[] b = new String[10];
        for (int i = 0; i < a.length; i++) {
            a[i] = prose(5_000 + 700 * i, "aggregates");
            b[i] = prose(4_000 + 900 * i, "factories");
        }
        UUID book = book("Equivalence " + System.nanoTime(), null, chapter("One", a), chapter("Two", b));
        // an overlap of k code points (with emoji and CJK extension B among them) and the same characters in the core
        jdbc.update("""
                UPDATE chunk SET text = repeat('x😀𠀀', 1 + ordinal % 5) || '😀 a 𠀀𠀁 ' || repeat('é😀', ordinal % 3) || text,
                    char_start = core_start - 3 * (1 + ordinal % 5) WHERE book_id = ?""", book);
        // an overlap that is longer than the text: the chunk's own text is empty
        jdbc.update("UPDATE chunk SET text = '😀𠀀', char_start = core_start - 5 WHERE book_id = ? AND ordinal = 3", book);

        BookId id = new BookId(book);
        List<PlacedChunk> full = index.contentChunks(id);
        List<SizedChunk> sized = index.contentOutlineSized(id);

        assertThat(full).anyMatch(c -> c.text().length() != c.text().codePointCount(0, c.text().length()));
        assertThat(full).anyMatch(c -> c.text().isEmpty());
        assertThat(sized).hasSameSizeAs(full);
        for (int i = 0; i < full.size(); i++) {
            assertThat(sized.get(i).chunk().id()).isEqualTo(full.get(i).id());
            assertThat(sized.get(i).chunk().text()).isEmpty();
            assertThat(sized.get(i).textLength()).as("chunk %d", i).isEqualTo(full.get(i).text().length());
        }
        for (int maxParts : new int[] {1, 3, 7, KnowledgeProperties.DEFAULT_MAX_PARTS}) {
            List<ExtractionPlan.Part> expected = ExtractionPlan.of(full, maxParts);
            List<ExtractionPlan.Part> actual = ExtractionPlan.ofSized(sized, maxParts);
            assertThat(actual).hasSameSizeAs(expected);
            for (int i = 0; i < expected.size(); i++) {
                ExtractionPlan.Part e = expected.get(i);
                ExtractionPlan.Part p = actual.get(i);
                assertThat(p.ordinal()).isEqualTo(e.ordinal());
                assertThat(p.title()).isEqualTo(e.title());
                assertThat(p.headingPath()).isEqualTo(e.headingPath());
                assertThat(p.chars()).isEqualTo(e.chars());
                assertThat(p.skip()).isEqualTo(e.skip());
                assertThat(p.chunks().stream().map(PlacedChunk::id).toList())
                        .isEqualTo(e.chunks().stream().map(PlacedChunk::id).toList());
                assertThat(p.chunks().stream().map(PlacedChunk::textHash).toList())
                        .isEqualTo(e.chunks().stream().map(PlacedChunk::textHash).toList());
            }
        }
        assertThat(ExtractionPlan.of(full, 100)).hasSizeGreaterThan(2);
    }
}
