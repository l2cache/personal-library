package com.personallibrary.retrieval;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The answer of {@link PassageRetriever}: what was searched (the scope's resolution), the passages, what the relevance
 * filter dropped, and how much work it took.
 *
 * @param outcome  {@code FOUND}; {@code NO_MATCHES} (the scope was searched and nothing matched); {@code SCOPE_UNUSABLE}
 *                 (nothing could be searched: see {@code scope.problem}); never an empty success for a scope that
 *                 could not be used
 * @param query    the query as searched (cut when too long, see {@code notes})
 * @param dropped  passages the relevance filter judged not relevant, in the order they were judged
 */
public record RetrievalResult(
        Outcome outcome,
        String query,
        ScopeResolution scope,
        RetrievalSettings settings,
        List<FoundPassage> passages,
        List<Dropped> dropped,
        List<MissingBook> booksWithoutEvidence,
        RelevanceReport relevance,
        RerankReport rerank,
        Stats stats,
        List<Note> notes) {

    public RetrievalResult {
        passages = List.copyOf(passages);
        dropped = List.copyOf(dropped);
        booksWithoutEvidence = List.copyOf(booksWithoutEvidence);
        notes = List.copyOf(notes);
    }

    /**
     * A book of the scope that contributed no passage: nothing in it cleared the evidence floor (or the relevance
     * filter dropped everything), so "no relevant passage found in {@code title}". At most
     * {@value #MAX_MISSING_LISTED} are listed; see {@code missingBookCount} in the stats for the total.
     */
    public record MissingBook(UUID bookId, String title) {
    }

    public static final int MAX_MISSING_LISTED = 50;

    /**
     * Whether the relevance filter did its work.
     *
     * @param requested the settings asked for it
     * @param applied   every passage that could be judged was; false when the filter could not run at all (the result
     *                  is then unfiltered) or was not requested
     * @param reason    why it was not applied or why some passages could not be judged; null otherwise
     * @param unjudged  passages kept without a verdict because the decision gave no usable answer for them
     */
    public record RelevanceReport(boolean requested, boolean applied, @Schema(nullable = true) String reason,
            int unjudged) {
        public static RelevanceReport off() {
            return new RelevanceReport(false, false, null, 0);
        }
    }

    /**
     * Whether the reranker ordered the candidates.
     *
     * @param requested  the search asked for it (the setting, or the configuration's default); false: nothing was
     *                   attempted, either because it is off or because its vendor cannot be called and nobody asked for it
     * @param applied    the candidates were ordered by the reranker's scores; false when it could not run (the result
     *                   is then in the similarity order) or was not requested
     * @param reason     why it could not run; null otherwise
     * @param candidates passages sent to the reranker
     * @param truncated  of those, passages cut to the length limit before they were sent
     * @param model      the model that scored, null when nothing was asked
     * @param callId     the {@code llm_call} row of the reranker call (purpose {@code SEARCH_RERANK}), null when no call was made
     * @param millis     time the reranker call took
     */
    public record RerankReport(boolean requested, boolean applied, @Schema(nullable = true) String reason,
            int candidates, int truncated, @Schema(nullable = true) String model, @Schema(nullable = true) UUID callId,
            long millis) {
        public static RerankReport off() {
            return new RerankReport(false, false, null, 0, 0, null, null, 0);
        }
    }

    public enum Outcome { FOUND, NO_MATCHES, SCOPE_UNUSABLE }

    public enum Note {
        /** The query was longer than {@value PassageRetriever#MAX_QUERY_CHARS} characters and was cut. */
        QUERY_TRUNCATED,
        /** The full-text leg uses at most 32 distinct words of the query. */
        FULL_TEXT_TERMS_LIMITED,
        /** The scope was a bibliography section: bibliography passages were included because it was chosen. */
        BIBLIOGRAPHY_INCLUDED_BY_SCOPE,
        /** The scope was a publisher-matter section (copyright, advertisements): its passages were included because it was chosen. */
        PUBLISHER_MATTER_INCLUDED_BY_SCOPE,
        /** Some books of the scope have no passage that clears the evidence floor; see {@code booksWithoutEvidence}. */
        NO_RELEVANT_PASSAGE_IN_BOOKS,
        /** The relevance filter could not judge some passages; they are kept and flagged NOT_JUDGED. */
        RELEVANCE_PARTLY_UNJUDGED,
        /** The relevance filter could not run (vendor failure): the result is not filtered; see {@code relevance.reason}. */
        RELEVANCE_UNAVAILABLE,
        /** Some books of the scope are not consulted; see {@code scope.excluded}. */
        BOOKS_EXCLUDED,
        /** The relevance filter judged fewer passages than the search returned (its candidate bound). */
        RELEVANCE_CANDIDATES_BOUNDED,
        /** The reranker could not run: the passages are in the similarity order; see {@code rerank.reason}. */
        RERANKER_UNAVAILABLE
    }

    /** A passage the relevance filter dropped. {@code probability} is null when the decision gave no usable answer. */
    public record Dropped(UUID chunkId, UUID bookId, String bookTitle, String headingPath, String excerpt,
            @Schema(nullable = true) Double probability) {
    }

    /**
     * @param traceId          ties together the {@code llm_call} rows of this search
     * @param vectorCandidates passages the vector leg returned for the pool
     * @param textCandidates   passages the full-text leg returned for the pool
     * @param pooled           candidates before diversification
     * @param missingBookCount books of the scope without evidence (the list holds at most {@value #MAX_MISSING_LISTED})
     * @param judged           passages sent to the relevance decision (without the memoised ones)
     * @param memoised         passages whose verdict was already known
     * @param embeddingCallId  the {@code llm_call} row of the query embedding, null when no embedding was needed
     * @param embeddingTokens  input tokens the vendor reported for it, null when not reported
     * @param decisionCallIds  the {@code llm_call} rows of the relevance decision
     * @param relevanceModel   the versioned model id that judged, null when nothing was asked
     */
    public record Stats(UUID traceId, int vectorCandidates, int textCandidates, int pooled, int judged,
            int memoised, int missingBookCount, @Schema(nullable = true) UUID embeddingCallId, @Schema(nullable = true) Integer embeddingTokens,
            List<UUID> decisionCallIds, @Schema(nullable = true) String relevanceModel, long resolveMs, long embedMs,
            long searchMs, long filterMs, long expandMs, long totalMs) {
        public Stats {
            decisionCallIds = List.copyOf(decisionCallIds);
        }
    }
}
