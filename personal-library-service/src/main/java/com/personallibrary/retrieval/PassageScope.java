package com.personallibrary.retrieval;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.CollectionMembership;

/**
 * Which books or which part of a book a search may return passages from. The scope is enforced in SQL, in the same
 * statement as the search, so nothing outside it can be returned whatever the ranking says.
 */
public sealed interface PassageScope {

    /** The books in the list. An empty list is a scope that holds nothing. */
    record Books(List<UUID> bookIds) implements PassageScope {
        public Books {
            bookIds = List.copyOf(bookIds);
        }
    }

    /**
     * The books a condition on a book id column holds, for example
     * {@code collectionMembership.predicate(collectionId, "cs.book_id", "scope_")}: the column MUST be {@code cs.book_id}
     * (the row of the book's chunk set) and the parameter names MUST start with {@code scope_} (they share the
     * statement with the search's own). The condition is evaluated once per book, not per chunk.
     */
    record BooksWhere(CollectionMembership.Predicate predicate) implements PassageScope {
    }

    /**
     * The chunks that start inside a range of one book's text: the range of a chapter or section, which includes all
     * its descendants ({@code SectionTree.Section.charStart/charEnd}). {@code textGeneration} is the generation of the
     * section tree the range comes from ({@code SectionTree.textGeneration}); chunks of another generation of the
     * text are not part of the scope, because their offsets mean something else.
     */
    record Span(UUID bookId, long textGeneration, long charStart, long charEnd) implements PassageScope {
    }

    /** Every book that is ready for questions. */
    record Library() implements PassageScope {
    }

    static PassageScope books(Collection<UUID> bookIds) {
        return new Books(List.copyOf(bookIds));
    }

    static PassageScope booksWhere(CollectionMembership.Predicate predicate) {
        return new BooksWhere(predicate);
    }

    static PassageScope span(UUID bookId, long textGeneration, long charStart, long charEnd) {
        return new Span(bookId, textGeneration, charStart, charEnd);
    }

    static PassageScope library() {
        return new Library();
    }
}
