package com.personallibrary.retrieval;

import java.util.List;

import com.personallibrary.model.CallContext;

/**
 * Finds the passages that answer a question inside a scope: resolves the scope, embeds the query (purpose QUERY, logged
 * in {@code llm_call}), searches the legs in the active embedding space, diversifies across books, optionally filters
 * by relevance (a classification decision), expands hits with their neighbours and returns passages that carry their
 * citation data ({@link FoundPassage}). Builds on {@link PassageSearch}; this is the port the answering code uses.
 */
public interface PassageRetriever {

    /** Longest query searched; a longer text is cut and the result says so ({@code QUERY_TRUNCATED}). */
    int MAX_QUERY_CHARS = 2000;
    /** Longest query accepted at all. */
    int MAX_ACCEPTED_QUERY_CHARS = 20_000;

    /**
     * @param context the purpose, trace, conversation and message the model calls are logged with; null starts a new
     *                trace with purpose {@code SEARCH}
     */
    record Request(String query, SourceScope scope, RetrievalSettings settings, CallContext context) {
        public Request {
            settings = settings == null ? RetrievalSettings.defaults() : settings;
        }

        public Request(String query, SourceScope scope, RetrievalSettings settings) {
            this(query, scope, settings, null);
        }
    }

    /**
     * Resolves the scope now and searches it.
     *
     * @throws com.personallibrary.shared.ApiException {@code QUERY_EMPTY}, {@code QUERY_TOO_LONG} (400)
     * @throws com.personallibrary.model.ModelException when the query cannot be embedded or the relevance decision
     *                                                  cannot be asked
     */
    RetrievalResult retrieve(Request request);

    /**
     * Searches a scope that was resolved already (a conversation keeps the resolution of its message, a follow-up
     * re-resolves); a resolution that is not usable gives {@code SCOPE_UNUSABLE}.
     */
    RetrievalResult retrieve(String query, ScopeResolution resolution, RetrievalSettings settings, CallContext context);

    /**
     * The passages of these chunks with their citation data, in reading order, as far as they lie inside the resolved scope:
     * a chunk of another book or outside a section span is not returned, whatever the ids say. No search, no model call.
     *
     * @throws ApiException {@code SCOPE_UNUSABLE}
     */
    List<FoundPassage> readChunks(ScopeResolution resolution, List<java.util.UUID> chunkIds);

    /**
     * The passages of one part of one book in reading order: the chunks whose own text starts in {@code [charStart,
     * charEnd)} of the book text, inside the resolved scope ({@code offset} chunks skipped, at most {@code limit}). Empty
     * when the book is not in the scope or the part lies outside a section span.
     *
     * @throws ApiException {@code SCOPE_UNUSABLE}
     */
    List<FoundPassage> readSpan(ScopeResolution resolution, java.util.UUID bookId, long charStart, long charEnd,
            int offset, int limit);
}
