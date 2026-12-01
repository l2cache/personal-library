package com.personallibrary.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SummaryPreambleTest {

    @Test
    void anOpeningThatTalksAboutTheInputsIsRemovedAndTheRestStartsWithACapital() {
        assertThat(SummaryPreamble.strip("Using only the passages available, the book explains builders [P1]."))
                .isEqualTo("The book explains builders [P1].");
        assertThat(SummaryPreamble.strip("Based on the provided summaries: the chapter covers roots."))
                .isEqualTo("The chapter covers roots.");
        assertThat(SummaryPreamble.strip("According to the passages I was given, the author argues for small tests."))
                .isEqualTo("The author argues for small tests.");
        assertThat(SummaryPreamble.strip("Here is a summary using only the available passages - the book is about DSLs."))
                .isEqualTo("The book is about DSLs.");
        assertThat(SummaryPreamble.strip("> Drawing on the retrieved excerpts, the chapter defines receivers."))
                .isEqualTo("> The chapter defines receivers.");
    }

    @Test
    void aSummaryWithoutSuchAnOpeningIsUnchanged() {
        String plain = "The book explains how builders use receivers [P1]. Using only the passages is not what it says.";
        assertThat(SummaryPreamble.strip(plain)).isEqualTo(plain);
        assertThat(SummaryPreamble.strip("From text to code, the chapter shows the compiler."))
                .isEqualTo("From text to code, the chapter shows the compiler.");
        for (String t : new String[] {"From context-free grammars to parsers, the book builds a compiler.",
                "Using information-theoretic measures, the author ranks terms.",
                "Based on evidence-based practice, the chapter argues for reviews.",
                "According to the author, tests come first.", "Based on chapter 3, the book explains roots."}) {
            assertThat(SummaryPreamble.strip(t)).isEqualTo(t);
        }
        assertThat(SummaryPreamble.strip("Based on the passages, the book explains roots."))
                .isEqualTo("The book explains roots.");
        assertThat(SummaryPreamble.strip("")).isEmpty();
        assertThat(SummaryPreamble.strip(null)).isEmpty();
        assertThat(SummaryPreamble.hasPreamble(plain)).isFalse();
        assertThat(SummaryPreamble.hasPreamble("Using only the passages available, x.")).isTrue();
    }

    @Test
    void aTextThatWouldBeEmptyAfterTheRemovalIsKept() {
        assertThat(SummaryPreamble.strip("Using only the passages available, "))
                .isEqualTo("Using only the passages available, ");
    }
}
