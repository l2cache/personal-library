package com.personallibrary.retrieval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.retrieval.RetrievalSettings.SearchMode;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A change to retrieval settings: only the fields that are given change, the rest stays as the settings it is applied to
 * had it (a null field means "keep", not "the default"; {@link RetrievalSettings} cannot say that, because it fills in the
 * default for every field it is not given). {@code {"limit": 2}} therefore changes the number of passages and nothing else.
 *
 * <p>Changing the {@code limit} keeps the rest valid: a per-book minimum or maximum above the new limit is lowered to it,
 * unless the patch sets them itself.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RetrievalPatch(
        @Schema(nullable = true) SearchMode mode,
        @Schema(nullable = true) Integer limit,
        @Schema(nullable = true) Integer candidates,
        @Schema(nullable = true) Double vectorWeight,
        @Schema(nullable = true) Double textWeight,
        @Schema(nullable = true) Integer rrfK,
        @Schema(nullable = true) Boolean diversify,
        @Schema(nullable = true) Integer perBookMin,
        @Schema(nullable = true) Integer perBookMax,
        @Schema(nullable = true) Integer neighbours,
        @Schema(nullable = true) Integer maxMergedChunks,
        @Schema(nullable = true) Boolean includeBibliography,
        @Schema(nullable = true) Boolean includePublisherMatter,
        @Schema(nullable = true) Double perBookFloor,
        @Schema(nullable = true) RelevancePatch relevance,
        @Schema(nullable = true) Boolean rewriteQuery,
        @Schema(nullable = true) Boolean rerank) {

    /** The relevance filter's settings, field by field like the rest. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RelevancePatch(@Schema(nullable = true) Boolean enabled, @Schema(nullable = true) Double threshold,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) Integer maxCandidates,
            @Schema(nullable = true) Integer minKept) {
    }

    /** The settings with this patch's fields in place of theirs. Invalid results are {@code RETRIEVAL_SETTINGS_INVALID}. */
    public RetrievalSettings applyTo(RetrievalSettings base) {
        RetrievalSettings.Relevance r = base.relevance();
        RetrievalSettings.Relevance relevanceNow = relevance == null ? r : new RetrievalSettings.Relevance(
                or(relevance.enabled(), r.enabled()), or(relevance.threshold(), r.threshold()),
                or(relevance.vendor(), r.vendor()), or(relevance.maxCandidates(), r.maxCandidates()),
                or(relevance.minKept(), r.minKept()));
        int newLimit = or(limit, base.limit());
        Integer min = perBookMin != null ? perBookMin
                : limit != null ? Integer.valueOf(Math.min(base.perBookMin(), newLimit)) : base.perBookMin();
        Integer max = perBookMax != null ? perBookMax
                : limit != null && base.perBookMax() != null ? Integer.valueOf(Math.min(base.perBookMax(), newLimit))
                : base.perBookMax();
        return new RetrievalSettings(base.version(), or(mode, base.mode()), newLimit,
                or(candidates, base.candidates()), or(vectorWeight, base.vectorWeight()),
                or(textWeight, base.textWeight()), or(rrfK, base.rrfK()), or(diversify, base.diversify()), min, max,
                or(neighbours, base.neighbours()), or(maxMergedChunks, base.maxMergedChunks()),
                or(includeBibliography, base.includeBibliography()),
                or(includePublisherMatter, base.includePublisherMatter()), or(perBookFloor, base.perBookFloor()),
                relevanceNow, or(rewriteQuery, base.rewriteQuery()), or(rerank, base.rerank()));
    }

    private static <T> T or(T given, T kept) {
        return given != null ? given : kept;
    }
}
