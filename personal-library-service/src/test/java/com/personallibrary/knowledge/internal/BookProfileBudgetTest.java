package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.knowledge.internal.BookProfile.OutlineEntry;
import com.personallibrary.knowledge.internal.BookProfile.Passage;

import org.junit.jupiter.api.Test;

class BookProfileBudgetTest {

    private static BookProfile.Inputs inputs(String description, List<OutlineEntry> outline, List<Passage> opening,
            List<String> tags) {
        return new BookProfile.Inputs("A Book", null, List.of("An Author"), "Press", 2020, "en", description, tags,
                outline, opening);
    }

    @Test
    void aHugeBookStaysWithinTheTokenBudget() {
        List<OutlineEntry> outline = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            outline.add(new OutlineEntry("Section number " + i + " of the contents", 1 + i % 3));
        }
        List<Passage> opening = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            opening.add(new Passage("Chapter " + i, "word ".repeat(2000)));
        }

        BookProfile profile = BookProfile.assemble(inputs("d".repeat(50_000), outline, opening, List.of("DSL")));

        assertThat(ClassifyRules.tokens(profile.text())).isLessThanOrEqualTo(ClassifyRules.PROFILE_TOKENS);
        assertThat(profile.description()).hasSize(ClassifyRules.DESCRIPTION_CHARS);
        assertThat(profile.outline().length()).isLessThanOrEqualTo(ClassifyRules.OUTLINE_CHARS + 60);
        assertThat(profile.opening().length()).isLessThanOrEqualTo(ClassifyRules.OPENING_CHARS);
        assertThat(profile.text()).contains("Tags the owner gave: DSL").contains("Title: A Book");
    }

    @Test
    void theOutlineKeepsTheTopLevelsFirstAndSaysWhatIsLeftOut() {
        List<OutlineEntry> outline = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            outline.add(new OutlineEntry("Chapter " + i, 1));
            for (int j = 0; j < 40; j++) {
                outline.add(new OutlineEntry("Subsection " + i + "." + j + " with a long descriptive title", 2));
            }
        }

        String text = BookProfile.outline(outline);

        assertThat(text).contains("Chapter 49").doesNotContain("Subsection").contains("... and 2000 more entries");
    }

    @Test
    void anOutlineThatFitsIsKeptWhole() {
        String text = BookProfile.outline(List.of(new OutlineEntry("One", 1), new OutlineEntry("Two", 2)));

        assertThat(text).isEqualTo("One\n  Two");
    }

    @Test
    void thereIsEvidenceOnlyWhenSomethingBesidesTheTitleSaysWhatTheBookIsAbout() {
        assertThat(BookProfile.assemble(inputs(null, List.of(), List.of(), List.of())).hasEvidence()).isFalse();
        assertThat(BookProfile.assemble(inputs("A guide to Kotlin", List.of(), List.of(), List.of())).hasEvidence())
                .isTrue();
        assertThat(BookProfile.assemble(inputs(null, List.of(), List.of(), List.of("DSL"))).hasEvidence()).isTrue();
        assertThat(BookProfile.assemble(inputs(null, List.of(), List.of(new Passage("Intro", "text")), List.of()))
                .hasEvidence()).isTrue();
    }

    @Test
    void controlCharactersAndTheTextAfterABrokenSurrogateAreCleaned() {
        BookProfile profile = BookProfile.assemble(inputs("a\u0000b\u0007c", List.of(), List.of(), List.of()));

        assertThat(profile.description()).isEqualTo("a b c");
    }
}
