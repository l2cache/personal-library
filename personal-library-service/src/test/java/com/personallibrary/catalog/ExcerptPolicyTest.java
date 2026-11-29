package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExcerptPolicyTest {

    private static final String LONG = ("The aggregate root guards the consistency boundary of the aggregate and "
            + "nothing outside may hold a reference to anything inside it except the root itself. ").repeat(6);

    @Test
    void fullQuotesTheTextAsItIs() {
        assertThat(ExcerptPolicy.FULL.apply("  A passage.  ")).isEqualTo("A passage.");
        assertThat(ExcerptPolicy.FULL.apply(LONG)).isEqualTo(LONG.strip());
    }

    @Test
    void shortKeepsATextWithinTheLimitAndCutsALongerOneAtAWord() {
        assertThat(ExcerptPolicy.SHORT.apply("A short passage.")).isEqualTo("A short passage.");

        String cut = ExcerptPolicy.SHORT.apply(LONG);

        assertThat(cut).endsWith("…");
        String kept = cut.substring(0, cut.length() - 1);
        assertThat(kept.length()).isLessThanOrEqualTo(ExcerptPolicy.SHORT_LIMIT);
        assertThat(LONG).startsWith(kept);
        assertThat(kept).doesNotEndWith(" ");
        assertThat(LONG.charAt(kept.length())).isEqualTo(' '); // cut at a word boundary
    }

    @Test
    void shortCountsCodePointsAndNeverSplitsASurrogatePair() {
        String text = "📚".repeat(ExcerptPolicy.SHORT_LIMIT + 10);

        String cut = ExcerptPolicy.SHORT.apply(text);

        assertThat(cut).endsWith("…");
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(ExcerptPolicy.SHORT_LIMIT + 1);
        assertThat(Character.isLowSurrogate(cut.charAt(cut.length() - 2))).isTrue();
    }

    @Test
    void noneQuotesNothingAndNothingIsNothing() {
        assertThat(ExcerptPolicy.NONE.apply("A passage.")).isNull();
        assertThat(ExcerptPolicy.FULL.apply(null)).isNull();
        assertThat(ExcerptPolicy.SHORT.apply("   ")).isNull();
    }
}
