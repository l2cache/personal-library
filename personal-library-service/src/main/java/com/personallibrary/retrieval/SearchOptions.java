package com.personallibrary.retrieval;

import java.util.EnumSet;
import java.util.Set;

import com.personallibrary.processing.SectionTree.Kind;

/**
 * @param spaceKey   the embedding space to search in ({@code vendor/model}); null: the active space. Only books that
 *                   are ready for questions in that space are searched, for every kind of search, so the vector and
 *                   the full-text leg of a hybrid search cover the same books
 * @param limit      how many passages to return
 * @param candidates how many passages the candidate pool of a hybrid search holds (the vector leg and the full-text leg
 *                   share it, 40 and 20 by default)
 * @param kinds      the kinds of section to return passages from; the default leaves out bibliographies
 */
public record SearchOptions(String spaceKey, int limit, int candidates, Set<Kind> kinds) {

    public static final Set<Kind> DEFAULT_KINDS;

    static {
        Set<Kind> kinds = EnumSet.allOf(Kind.class);
        kinds.remove(Kind.BIBLIOGRAPHY);
        DEFAULT_KINDS = Set.copyOf(kinds);
    }

    public SearchOptions {
        if (limit < 1 || limit > 500) {
            throw new IllegalArgumentException("limit must be 1..500");
        }
        candidates = Math.max(candidates, limit);
        kinds = kinds == null || kinds.isEmpty() ? DEFAULT_KINDS : Set.copyOf(kinds);
    }

    public static SearchOptions of(int limit) {
        return new SearchOptions(null, limit, Math.max(limit * 4, 40), null);
    }

    public SearchOptions inSpace(String key) {
        return new SearchOptions(key, limit, candidates, kinds);
    }

    /** The same options returning {@code newLimit} passages (the pool size is kept, at least the limit). */
    public SearchOptions withLimit(int newLimit) {
        return new SearchOptions(spaceKey, newLimit, candidates, kinds);
    }

    public SearchOptions withKinds(Set<Kind> kinds) {
        return new SearchOptions(spaceKey, limit, candidates, kinds);
    }
}
