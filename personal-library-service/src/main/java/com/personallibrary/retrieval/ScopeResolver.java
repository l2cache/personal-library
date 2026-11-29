package com.personallibrary.retrieval;

/**
 * Turns a {@link SourceScope} into what a question will consult, now. Collections are evaluated at this moment (a smart
 * collection follows its matching books); books that are not ready for questions in the active embedding space are
 * reported with the reason, never dropped silently; a scope that cannot be used says why instead of becoming empty or
 * wider.
 *
 * <p>A section scope is bound to the book's <em>current</em> section tree and text generation. When the tree was
 * rebuilt since the scope was made (new section ids) the section is found again by its {@link SectionLocator}: the
 * path of titles from the top, and which of the equally named sections it is. A section whose title path no longer
 * exists is {@code SECTION_NOT_FOUND}; the scope is not moved to a neighbour.
 */
public interface ScopeResolver {

    /** Resolves in the active embedding space. */
    ScopeResolution resolve(SourceScope scope);

    /** A stored scope; one that cannot be read resolves to "cannot be used" ({@code SCOPE_UNREADABLE}). */
    ScopeResolution resolve(StoredScope stored);

    /**
     * The scope to store: a section scope gets the id and the {@link SectionLocator} of the section in the current tree;
     * any other scope is returned as it is.
     *
     * @throws com.personallibrary.shared.ApiException {@code SCOPE_INVALID} (400) when the section cannot be found
     */
    SourceScope anchor(SourceScope scope);
}
