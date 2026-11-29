package com.personallibrary.retrieval;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.personallibrary.processing.SectionTree.Kind;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What a {@link SourceScope} means <em>now</em>: the books a question will consult (with their readiness), the section
 * span if there is one, and everything the scope names or would hold that is left out, each with the reason. Made by
 * {@link ScopeResolver#resolve} when the question is asked; a conversation keeps it with the message so the answer can
 * always be explained.
 *
 * <p>{@link #usable()} is false when nothing can be consulted: {@link #problem()} says why ({@link ProblemCode}). A
 * scope that cannot be used is never widened (a collection that needs attention does not become the library) and never
 * silently empty.
 *
 * @param scope        the scope as asked, with a section scope anchored to the current tree when it could be
 * @param spaceKey     the embedding space the books must be ready in (the active space)
 * @param books        the books that will be consulted, at most {@value #LISTED_BOOKS}; see {@code bookCount}
 * @param bookCount    how many books will be consulted
 * @param excluded     books left out, at most {@value #LISTED_BOOKS}; see {@code excludedCount}
 * @param excludedCount how many books are left out
 * @param section      the span for a section scope
 * @param collection   the collection of a collection scope
 * @param bookIds      ids of all consulted books (not only the listed ones); not part of the JSON
 * @param searchScope  what a search runs on: the entire library and a collection as conditions evaluated in SQL (never
 *                     a list of thousands of ids), selected books as a list of at most {@value SourceScope#MAX_BOOKS},
 *                     a section as its character range; not part of the JSON
 */
public record ScopeResolution(
        SourceScope scope,
        String spaceKey,
        Instant resolvedAt,
        boolean usable,
        @Schema(nullable = true) Problem problem,
        List<ConsultedBook> books,
        int bookCount,
        List<Exclusion> excluded,
        int excludedCount,
        @Schema(nullable = true) SectionSpan section,
        @Schema(nullable = true) CollectionInfo collection,
        @JsonIgnore List<UUID> bookIds,
        @JsonIgnore PassageScope searchScope) {

    /** The most books listed in {@code books} and in {@code excluded}. */
    public static final int LISTED_BOOKS = 200;

    public ScopeResolution {
        books = List.copyOf(books);
        excluded = List.copyOf(excluded);
        bookIds = List.copyOf(bookIds);
    }

    /** Why a scope cannot be used. */
    public enum ProblemCode {
        /** The scope JSON could not be read by this version. */
        SCOPE_UNREADABLE,
        /** The section has an empty range: it holds no text of its own, nor does anything below it. */
        SECTION_EMPTY,
        COLLECTION_NOT_FOUND,
        /** A smart collection refers to a tag, author or category that was deleted. */
        COLLECTION_NEEDS_ATTENTION,
        /** A smart collection's stored criteria cannot be read. */
        COLLECTION_UNREADABLE,
        COLLECTION_EMPTY,
        BOOK_NOT_FOUND,
        SECTION_NOT_FOUND,
        /** The book has no section tree for its current text (not built yet, or being rebuilt). */
        SECTION_TREE_UNAVAILABLE,
        /** The section could not be placed in the book text (no range). */
        SECTION_NOT_PLACED,
        /** Contents and index sections hold no passages. */
        SECTION_NOT_SEARCHABLE,
        /** No book of the scope is ready for questions in the space. */
        NO_READY_BOOKS,
        /** The library holds no book. */
        LIBRARY_EMPTY
    }

    public record Problem(ProblemCode code, String message) {
    }

    public record ConsultedBook(UUID bookId, String title, List<String> authors) {
    }

    /** Why a book of the scope is not consulted. */
    public enum ExclusionReason {
        /** Deleted, or not catalogued yet. */
        NOT_IN_LIBRARY,
        /** Processing is not finished (or has not started). */
        INDEXING_IN_PROGRESS,
        INDEXING_FAILED,
        /** The PDF has no text layer. */
        NO_TEXT_LAYER,
        /** Indexed, but not embedded in the active space. */
        NOT_EMBEDDED_IN_SPACE,
        /** The book has a text but no passage to index. */
        NOTHING_TO_INDEX,
        /** The passages were cut from an older text than the section tree: the book is being rebuilt. */
        PASSAGES_OUTDATED
    }

    /** @param title null when the book is not in the library; @param detail a sentence for the owner */
    public record Exclusion(UUID bookId, @Schema(nullable = true) String title, ExclusionReason reason, String detail) {
    }

    public enum Rebinding {
        /** The section was found by its id. */
        ID,
        /** The id is not in the current tree (it was rebuilt); found by the path of titles. */
        HEADING_PATH
    }

    /**
     * The part of a book's text a section scope covers: the whole range of the section including every descendant,
     * in the current text generation.
     *
     * @param headingPath titles from the top-level section to this one
     */
    public record SectionSpan(UUID bookId, UUID sectionId, String title, Kind kind, int level, List<String> headingPath,
            long textGeneration, long charStart, long charEnd, @Schema(nullable = true) Integer pdfPageStart,
            @Schema(nullable = true) Integer pdfPageEnd, @Schema(nullable = true) String printedPageLabel,
            Rebinding reboundBy) {
    }

    public record CollectionInfo(UUID id, @Schema(nullable = true) String name, String state) {
    }

    /** The books to search: exactly the consulted ones. Null when the scope is not usable. */
    @JsonIgnore
    public PassageScope passageScope() {
        if (!usable) {
            return null;
        }
        return searchScope;
    }

    @JsonIgnore
    public boolean searchesWholeBooks() {
        return section == null;
    }
}
