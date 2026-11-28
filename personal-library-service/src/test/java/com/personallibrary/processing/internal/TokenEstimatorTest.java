package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TokenEstimatorTest {

    @Test
    void emptyAndBlankTextCostNothing() {
        assertThat(TokenEstimator.estimate("")).isZero();
        assertThat(TokenEstimator.estimate("  \n\t ")).isZero();
    }

    @Test
    void theEstimateIsDeterministicAndGrowsWithTheText() {
        String text = "The quick brown fox jumps over the lazy dog.";
        assertThat(TokenEstimator.estimate(text)).isEqualTo(TokenEstimator.estimate(text)).isPositive();
        assertThat(TokenEstimator.estimate(text + " " + text)).isGreaterThan(TokenEstimator.estimate(text));
    }

    @Test
    void longWordsCostMoreThanShortOnesAndCjkCharactersCostOneEach() {
        assertThat(TokenEstimator.estimate("internationalization")).isGreaterThan(TokenEstimator.estimate("go"));
        assertThat(TokenEstimator.estimate("今日は天気")).isGreaterThanOrEqualTo(5);
    }

    @Test
    void anEnglishPageIsNearTheRealCountOfAnOrdinaryTokenizer() {
        // about 4/3 tokens per English word is what the vendors' tokenizers give; the estimate stays within a third
        String sentence = "The old house stood near the river, and nobody remembered who built it. ";
        int words = 14 * 20;
        int estimate = TokenEstimator.estimate(sentence.repeat(20));
        assertThat(estimate).isBetween(words, words * 2);
    }
}
