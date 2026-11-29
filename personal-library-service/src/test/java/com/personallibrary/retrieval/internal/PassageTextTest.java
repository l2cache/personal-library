package com.personallibrary.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;

import org.junit.jupiter.api.Test;

class PassageTextTest {

    private static Passage chunk(String text, long charStart, long coreStart, long charEnd) {
        return new Passage(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Kind.CHAPTER, "T", "T", text,
                charStart, coreStart, charEnd, 1, 1, null, null, 0, 0, null, null, 1);
    }

    @Test
    void theOverlapOfTheNextChunkIsNotRepeated() {
        String first = "Alpha beta gamma. The quick brown fox jumps over the lazy dog.";
        String overlap = " The quick brown fox jumps over the lazy dog.";
        String second = overlap + " Then it slept.";
        // core of the second chunk starts after the overlap
        Passage a = chunk(first, 0, 0, first.length());
        Passage b = chunk(second, first.length() - overlap.length(), first.length(), first.length() + 15);

        assertThat(PassageText.join(List.of(a, b))).isEqualTo(first + " Then it slept.");
    }

    @Test
    void chunksWithoutOverlapAreJoinedByALineBreak() {
        Passage a = chunk("First paragraph.", 0, 0, 16);
        Passage b = chunk("Second paragraph.", 16, 16, 33);
        assertThat(PassageText.join(List.of(a, b))).isEqualTo("First paragraph.\nSecond paragraph.");
    }

    @Test
    void anOverlapThatCannotBeFoundIsKeptRatherThanGuessed() {
        // the previous chunk's text lost a header line the overlap still has: nothing matches, nothing is cut
        Passage a = chunk("Some text that ends here and now.", 0, 0, 33);
        Passage b = chunk("different words in the overlap. And the new text.", 20, 33, 50);
        assertThat(PassageText.join(List.of(a, b))).endsWith("different words in the overlap. And the new text.");
    }

    @Test
    void aSingleChunkIsReturnedAsIs() {
        assertThat(PassageText.join(List.of(chunk("Only.", 0, 0, 5)))).isEqualTo("Only.");
    }
}
