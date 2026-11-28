package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.processing.SectionTree.Source;
import com.personallibrary.processing.internal.SectionSelection.Attempt;

import org.junit.jupiter.api.Test;

class SectionSelectionTest {

    private static Attempt attempt(Source source, int entries, int placed) {
        return new Attempt(source, source.name().toLowerCase(), entries, placed, null);
    }

    @Test
    void aCoarseOutlineLosesToARichContents() {
        Attempt outline = attempt(Source.OUTLINE, 3, 3);
        Attempt contents = attempt(Source.TOC, 60, 54);

        assertThat(SectionSelection.choose(List.of(outline, contents))).containsSame(contents);
    }

    @Test
    void aRichOutlineBeatsAHalfMappedContents() {
        Attempt outline = attempt(Source.OUTLINE, 80, 80);
        Attempt contents = attempt(Source.TOC, 60, 33);

        assertThat(SectionSelection.choose(List.of(contents, outline))).containsSame(outline);
    }

    @Test
    void aContentsThatPlacesLessThanHalfIsNotUsable() {
        Attempt contents = attempt(Source.TOC, 60, 29);

        assertThat(contents.eligible()).isFalse();
        assertThat(SectionSelection.choose(List.of(contents))).isEmpty();
    }

    @Test
    void tooFewEntriesAreNotATree() {
        assertThat(SectionSelection.choose(List.of(attempt(Source.OUTLINE, 2, 2)))).isEmpty();
    }

    @Test
    void closeScoresGoToTheMoreTrustworthySource() {
        Attempt outline = attempt(Source.OUTLINE, 40, 40);
        Attempt contents = attempt(Source.TOC, 40, 39);

        assertThat(SectionSelection.choose(List.of(outline, contents))).containsSame(contents);
        assertThat(SectionSelection.reason(List.of(outline, contents), contents)).contains("more trustworthy");
    }
}
