package com.personallibrary.processing.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The one place for the sizes of chunks and embedding requests ({@code personal-library.indexing}). Token counts are
 * {@link TokenEstimator} estimates.
 *
 * @param chunkTargetTokens   a chunk is closed at a paragraph or sentence end once it reaches this size
 * @param chunkMaxTokens      no chunk is longer, a sentence that is longer is cut at words
 * @param chunkMinTokens      a chunk shorter than this at the end of a section's text is joined to the one before it
 * @param overlapFraction     the share of the target that a chunk repeats from the one before it in the same text
 * @param embedBatchTexts     most texts in one embedding request (the vendor's own limit applies as well)
 * @param embedBatchTokens    most estimated tokens in one embedding request (the vendor's own limit applies as well)
 */
@ConfigurationProperties("personal-library.indexing")
public record IndexingProperties(
        @DefaultValue("700") int chunkTargetTokens,
        @DefaultValue("900") int chunkMaxTokens,
        @DefaultValue("80") int chunkMinTokens,
        @DefaultValue("0.15") double overlapFraction,
        @DefaultValue("64") int embedBatchTexts,
        @DefaultValue("40000") int embedBatchTokens) {

    public IndexingProperties {
        if (chunkTargetTokens < 20 || chunkMaxTokens < chunkTargetTokens || chunkMinTokens < 0
                || overlapFraction < 0 || overlapFraction >= 0.5 || embedBatchTexts < 1 || embedBatchTokens < 100) {
            throw new IllegalArgumentException("Invalid personal-library.indexing settings");
        }
    }

    int overlapTokens() {
        return (int) Math.round(chunkTargetTokens * overlapFraction);
    }

    /** The settings of the tests and of code that has none configured. */
    static IndexingProperties defaults() {
        return new IndexingProperties(700, 900, 80, 0.15, 64, 40000);
    }

    /** What a change of these values means for stored chunks: part of the chunk set's fingerprint. */
    String chunkingFingerprint() {
        return "t" + chunkTargetTokens + "/m" + chunkMaxTokens + "/n" + chunkMinTokens + "/o" + overlapFraction + "/v"
                + SectionBoundedChunker.VERSION;
    }
}
