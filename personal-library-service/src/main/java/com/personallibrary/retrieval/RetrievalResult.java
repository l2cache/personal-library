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
        Stats stats,
        List<Note> notes) {

    public RetrievalResult {
        passages = List.copyOf(passages);
        dropped = List.copyOf(dropped);
        notes = List.copyOf(notes);
    }

    public enum Outcome { FOUND, NO_MATCHES, SCOPE_UNUSABLE }

    public enum Note {
        /** The query was longer than {@value PassageRetriever#MAX_QUERY_CHARS} characters and was cut. */
        QUERY_TRUNCATED,
        /** The full-text leg uses at most 32 distinct words of the query. */
        FULL_TEXT_TERMS_LIMITED,
        /** The scope was a bibliography section: bibliography passages were included because it was chosen. */
        BIBLIOGRAPHY_INCLUDED_BY_SCOPE,
        /** Some books of the scope are not consulted; see {@code scope.excluded}. */
        BOOKS_EXCLUDED,
        /** The relevance filter judged fewer passages than the search returned (its candidate bound). */
        RELEVANCE_CANDIDATES_BOUNDED
    }

    /** A passage the relevance filter dropped. {@code probability} is null when the decision gave no usable answer. */
    public record Dropped(UUID chunkId, UUID bookId, String bookTitle, String headingPath, String excerpt,
            @Schema(nullable = true) Double probability) {
    }

    /**
     * @param traceId          ties together the {@code llm_call} rows of this search
     * @param vectorCandidates passages the vector leg returned for the pool
     * @param textCandidates   passages the full-text leg returned for the pool
     * @param pooled           fused candidates before diversification
     * @param probedBooks      books searched on their own because the pool had nothing of them
     * @param judged           passages sent to the relevance decision (without the memoised ones)
     * @param memoised         passages whose verdict was already known
     * @param embeddingCallId  the {@code llm_call} row of the query embedding, null when no embedding was needed
     * @param embeddingTokens  input tokens the vendor reported for it, null when not reported
     * @param decisionCallIds  the {@code llm_call} rows of the relevance decision
     * @param relevanceModel   the versioned model id that judged, null when nothing was asked
     */
    public record Stats(UUID traceId, int vectorCandidates, int textCandidates, int pooled, int probedBooks, int judged,
            int memoised, @Schema(nullable = true) UUID embeddingCallId, @Schema(nullable = true) Integer embeddingTokens,
            List<UUID> decisionCallIds, @Schema(nullable = true) String relevanceModel, long resolveMs, long embedMs,
            long searchMs, long filterMs, long expandMs, long totalMs) {
        public Stats {
            decisionCallIds = List.copyOf(decisionCallIds);
        }
    }
}
