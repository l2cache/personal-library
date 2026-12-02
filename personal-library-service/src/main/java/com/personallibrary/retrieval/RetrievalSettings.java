package com.personallibrary.retrieval;

import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * Everything that shapes what a search returns, as one explicit, versioned value: a conversation keeps it with each
 * answer so the owner can later ask again with other settings. Every component may be null in JSON (and a missing
 * {@code version} is 1): the compact constructor fills the documented default, so {@code {}} is the default settings
 * and old stored values stay readable when components are added. A newer version than this code knows is
 * {@code RETRIEVAL_SETTINGS_INVALID}; unknown properties are ignored.
 *
 * <p>Defaults (see {@link #defaults()}):
 * <ul>
 *   <li>{@code mode} HYBRID: the candidate pool is the best passages of the vector leg and of the full-text leg (40 and
 *       20 of 60 by default, {@code personal-library.retrieval.pool.*}), each passage once, ordered by cosine similarity
 *       to the query; the reranker, when it runs, orders the pool.</li>
 *   <li>{@code limit} 10 passages; {@code candidates} 60: the size of the pool that is reranked and diversified (the two
 *       legs share it in the configured proportion).</li>
 *   <li>{@code vectorWeight}, {@code textWeight}, {@code rrfK}: no longer used (the weighted reciprocal rank fusion
 *       they belonged to is gone); the components are still read and written so that stored settings and the API keep
 *       their shape, and their validation is unchanged.</li>
 *   <li>{@code diversify} true: in a scope of several books every book with a candidate gets {@code perBookMin} (2)
 *       slots (at most the limit) before the rest is filled by score, and no book gets more than {@code perBookMax} (null: half of the
 *       limit, rounded up).</li>
 *   <li>{@code neighbours} 1: chunks added on each side of a hit (same section, no overlap counted twice), at most
 *       {@code maxMergedChunks} (5) in one passage.</li>
 *   <li>{@code includeBibliography} false, {@code includePublisherMatter} false (copyright, credits, advertisements,
 *       about the author). Contents and index never.</li>
 *   <li>{@code perBookFloor} 0.05: in a multi-book scope a book is guaranteed {@code perBookMin} places only for passages
 *       whose cosine similarity to the query is at least this fraction of the best passage's similarity (see
 *       {@code Diversifier}).</li>
 *   <li>{@code relevance}: off by default; see {@link Relevance}.</li>
 *   <li>{@code rewriteQuery} true: a conversation turns a follow-up question into a standalone search query before it
 *       searches; false searches the question as typed. The retriever itself searches the query it is given and ignores
 *       this flag.</li>
 *   <li>{@code rerank} null: the reranker follows the configuration ({@code personal-library.retrieval.rerank.enabled},
 *       by default on while its vendor can be called); false: this search is not reranked; true: it is, and a reranker
 *       that cannot be called is reported.</li>
 * </ul>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RetrievalSettings(
        @Schema(nullable = true) Integer version,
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
        @Schema(nullable = true) Relevance relevance,
        @Schema(nullable = true) Boolean rewriteQuery,
        @Schema(nullable = true) Boolean rerank) {

    public static final int CURRENT_VERSION = 1;
    public static final int MAX_LIMIT = 50;
    public static final int MAX_CANDIDATES = 200;

    public enum SearchMode { HYBRID, VECTOR, FULL_TEXT }

    /**
     * The relevance filter: a classification decision ({@code answer/passage-relevance}) asks, for each of the first
     * {@code maxCandidates} passages, whether it bears on the question. A passage whose probability is below the
     * threshold is not relevant and is dropped (and reported).
     *
     * @param enabled       default false
     * @param threshold     probability a passage needs to count as relevant, 0..1; null: the decision file's own
     *                      {@code accept-at} (calibrated per vendor)
     * @param vendor        {@code typesafe} (Jev, the default) or {@code openai}; null: the vendor of the decision file
     * @param maxCandidates how many passages are judged, bounded because every one is a decision question (default
     *                      20, at least the limit, at most 50)
     * @param minKept       fewest passages that stay even when fewer are relevant (the most probable ones, marked as
     *                      kept without being relevant); default 0
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Relevance(@Schema(nullable = true) Boolean enabled, @Schema(nullable = true) Double threshold,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) Integer maxCandidates,
            @Schema(nullable = true) Integer minKept) {

        public Relevance {
            enabled = enabled == null ? Boolean.FALSE : enabled;
            if (threshold != null && (threshold < 0 || threshold > 1 || threshold.isNaN())) {
                throw invalid("The relevance threshold is between 0 and 1");
            }
            vendor = vendor == null || vendor.isBlank() ? null : vendor.strip().toLowerCase(java.util.Locale.ROOT);
            if (vendor != null && !Set.of("typesafe", "openai").contains(vendor)) {
                throw invalid("The relevance vendor is typesafe or openai");
            }
            if (maxCandidates != null && (maxCandidates < 1 || maxCandidates > 50)) {
                throw invalid("The relevance filter judges 1 to 50 passages");
            }
            minKept = minKept == null ? 0 : minKept;
            if (minKept < 0 || minKept > 50) {
                throw invalid("minKept is between 0 and 50");
            }
        }

        /** How many passages are judged: the setting, at least 20 and never fewer than the {@code limit} that is returned. */
        public int candidates(int limit) {
            return Math.max(limit, maxCandidates == null ? 20 : maxCandidates);
        }

        public static Relevance off() {
            return new Relevance(null, null, null, null, null);
        }
    }

    public RetrievalSettings {
        version = version == null ? 1 : version;
        if (version < 1 || version > CURRENT_VERSION) {
            throw invalid("The retrieval settings have version " + version + "; this application reads versions 1 to "
                    + CURRENT_VERSION);
        }
        mode = mode == null ? SearchMode.HYBRID : mode;
        limit = limit == null ? 10 : limit;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw invalid("limit is between 1 and " + MAX_LIMIT);
        }
        candidates = candidates == null ? 60 : candidates;
        if (candidates < limit || candidates > MAX_CANDIDATES) {
            throw invalid("candidates is between the limit and " + MAX_CANDIDATES);
        }
        vectorWeight = weight(vectorWeight, "vectorWeight");
        textWeight = weight(textWeight, "textWeight");
        if (mode == SearchMode.HYBRID && vectorWeight == 0 && textWeight == 0) {
            throw invalid("A hybrid search needs a weight above 0 for one of its legs");
        }
        rrfK = rrfK == null ? 60 : rrfK;
        if (rrfK < 1 || rrfK > 1000) {
            throw invalid("rrfK is between 1 and 1000");
        }
        diversify = diversify == null ? Boolean.TRUE : diversify;
        perBookMin = perBookMin == null ? Math.min(2, limit) : perBookMin;
        if (perBookMin < 0 || perBookMin > limit) {
            throw invalid("perBookMin is between 0 and the limit");
        }
        if (perBookMax != null && (perBookMax < Math.max(1, perBookMin) || perBookMax > limit)) {
            throw invalid("perBookMax is between perBookMin (at least 1) and the limit");
        }
        neighbours = neighbours == null ? 1 : neighbours;
        if (neighbours < 0 || neighbours > 3) {
            throw invalid("neighbours is between 0 and 3");
        }
        maxMergedChunks = maxMergedChunks == null ? 5 : maxMergedChunks;
        if (maxMergedChunks < 1 || maxMergedChunks > 9) {
            throw invalid("maxMergedChunks is between 1 and 9");
        }
        includeBibliography = includeBibliography == null ? Boolean.FALSE : includeBibliography;
        relevance = relevance == null ? Relevance.off() : relevance;
        includePublisherMatter = includePublisherMatter == null ? Boolean.FALSE : includePublisherMatter;
        rewriteQuery = rewriteQuery == null ? Boolean.TRUE : rewriteQuery;
        perBookFloor = perBookFloor == null ? 0.05 : perBookFloor;
        if (perBookFloor.isNaN() || perBookFloor < 0 || perBookFloor > 1) {
            throw invalid("perBookFloor is between 0 and 1");
        }
    }

    public static RetrievalSettings defaults() {
        return new RetrievalSettings(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null);
    }

    /** Section kinds a search may return passages from: never contents or index; bibliography only on request. */
    public Set<Kind> kinds() {
        java.util.EnumSet<Kind> kinds = java.util.EnumSet.allOf(Kind.class);
        kinds.remove(Kind.CONTENTS);
        kinds.remove(Kind.INDEX);
        if (!includeBibliography) {
            kinds.remove(Kind.BIBLIOGRAPHY);
        }
        if (!includePublisherMatter) {
            kinds.remove(Kind.PUBLISHER_MATTER);
        }
        return kinds;
    }

    /**
     * The settings with every default and derived value written out (what a search really uses): the per-book cap
     * (half the limit rounded up unless set) and the number of passages the relevance filter judges (20, at least the
     * limit).
     */
    public RetrievalSettings effective() {
        Relevance r = relevance;
        return new RetrievalSettings(version, mode, limit, candidates, vectorWeight, textWeight, rrfK, diversify,
                perBookMin, effectivePerBookMax(), neighbours, maxMergedChunks, includeBibliography,
                includePublisherMatter, perBookFloor, new Relevance(r.enabled(), r.threshold(), r.vendor(),
                        r.candidates(limit), Math.min(r.minKept(), r.candidates(limit))), rewriteQuery, rerank);
    }

    /** The cap per book in a multi-book scope. */
    public int effectivePerBookMax() {
        return perBookMax != null ? perBookMax : Math.max(Math.max(1, perBookMin), (limit + 1) / 2);
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public String toJson() {
        return JSON.writeValueAsString(this);
    }

    /** Throws {@code RETRIEVAL_SETTINGS_INVALID} (400) for JSON that is not readable settings. */
    public static RetrievalSettings fromJson(String json) {
        try {
            RetrievalSettings read = JSON.readValue(json, RetrievalSettings.class);
            return read == null ? defaults() : read;
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            throw invalid("The retrieval settings cannot be read: " + cause.getMessage());
        }
    }

    private static Double weight(Double value, String name) {
        double w = value == null ? 1.0 : value;
        if (Double.isNaN(w) || w < 0 || w > 10) {
            throw invalid(name + " is between 0 and 10");
        }
        return w;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "RETRIEVAL_SETTINGS_INVALID", message);
    }
}
