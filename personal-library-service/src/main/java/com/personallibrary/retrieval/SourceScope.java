package com.personallibrary.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which books a question may consult, as the owner chose it: the whole library, a collection, selected books, one book,
 * or one chapter or section of a book. A scope is a <em>value</em>: it names books, a collection or a section but
 * does not say which books that is today. {@link ScopeResolver#resolve} does that, every time a question is asked, and
 * says what will really be consulted and what is left out and why.
 *
 * <p>A scope is validated when it is made (ids present, at most {@value #MAX_BOOKS} selected books, no duplicates) and
 * serialises to versioned JSON ({@link ScopeDocument}, {@link #toJson}) that {@link #fromJson} and {@link StoredScope}
 * read tolerantly.
 */
public sealed interface SourceScope {

    int CURRENT_VERSION = 1;
    /** Most books in a {@link SelectedBooks} scope. */
    int MAX_BOOKS = 200;

    ScopeKind kind();

    /** Every book that is ready for questions. */
    record Library() implements SourceScope {
        @Override
        public ScopeKind kind() {
            return ScopeKind.LIBRARY;
        }
    }

    /** The books of a collection, evaluated when the question is asked (a smart collection follows its criteria). */
    record OfCollection(UUID collectionId) implements SourceScope {
        public OfCollection {
            require(collectionId, "collectionId");
        }

        @Override
        public ScopeKind kind() {
            return ScopeKind.COLLECTION;
        }
    }

    /** An explicit list of books, in the owner's order, without duplicates. */
    record SelectedBooks(List<UUID> bookIds) implements SourceScope {
        public SelectedBooks {
            if (bookIds == null || bookIds.isEmpty()) {
                throw invalid("Select at least one book");
            }
            LinkedHashSet<UUID> distinct = new LinkedHashSet<>(bookIds);
            if (distinct.contains(null)) {
                throw invalid("A selected book has no id");
            }
            if (distinct.size() > MAX_BOOKS) {
                throw invalid("At most " + MAX_BOOKS + " books can be selected; use a collection for more");
            }
            bookIds = List.copyOf(distinct);
        }

        @Override
        public ScopeKind kind() {
            return ScopeKind.SELECTED_BOOKS;
        }
    }

    /** One book. */
    record OneBook(UUID bookId) implements SourceScope {
        public OneBook {
            require(bookId, "bookId");
        }

        @Override
        public ScopeKind kind() {
            return ScopeKind.BOOK;
        }
    }

    /**
     * A chapter or section with everything below it. {@code sectionId} is the id in the book's current section tree
     * when the scope was made; {@code locator} says which section that was in terms that survive a rebuild of the tree
     * ({@link SectionLocator}). At least one is needed; {@link ScopeResolver#anchor} fills the missing one from the
     * current tree, and a conversation stores the anchored scope.
     */
    record OfSection(UUID bookId, UUID sectionId, SectionLocator locator) implements SourceScope {
        public OfSection {
            require(bookId, "bookId");
            if (sectionId == null && locator == null) {
                throw invalid("A section scope needs a sectionId or a locator");
            }
        }

        @Override
        public ScopeKind kind() {
            return ScopeKind.SECTION;
        }
    }

    // ----- JSON

    JsonMapper JSON = JsonMapper.builder().build();

    /** The flat, versioned form that is stored and sent over the API. */
    default ScopeDocument document() {
        return switch (this) {
            case Library l -> new ScopeDocument(CURRENT_VERSION, kind(), null, null, null, null, null);
            case OfCollection c -> new ScopeDocument(CURRENT_VERSION, kind(), null, null, c.collectionId(), null, null);
            case SelectedBooks b -> new ScopeDocument(CURRENT_VERSION, kind(), null, b.bookIds(), null, null, null);
            case OneBook b -> new ScopeDocument(CURRENT_VERSION, kind(), b.bookId(), null, null, null, null);
            case OfSection s -> new ScopeDocument(CURRENT_VERSION, kind(), s.bookId(), null, null, s.sectionId(),
                    s.locator());
        };
    }

    default String toJson() {
        return JSON.writeValueAsString(document());
    }

    /**
     * @throws ApiException {@code SCOPE_INVALID} (400) when the document is incomplete, of a newer version or of an
     *                      unknown kind
     */
    static SourceScope of(ScopeDocument document) {
        if (document == null) {
            throw invalid("The scope is missing");
        }
        int version = document.version() == null ? 1 : document.version();
        if (version < 1 || version > CURRENT_VERSION) {
            throw invalid("The scope has version " + version + "; this application reads versions 1 to "
                    + CURRENT_VERSION);
        }
        if (document.kind() == null) {
            throw invalid("The scope has no kind");
        }
        return switch (document.kind()) {
            case LIBRARY -> new Library();
            case COLLECTION -> new OfCollection(document.collectionId());
            case SELECTED_BOOKS -> new SelectedBooks(document.bookIds() == null ? List.of()
                    : new ArrayList<>(document.bookIds()));
            case BOOK -> new OneBook(document.bookId());
            case SECTION -> new OfSection(document.bookId(), document.sectionId(), document.locator());
        };
    }

    /**
     * Reads stored scope JSON. Throws {@code SCOPE_INVALID} for text that is not a scope; callers that must not fail
     * on one bad row use {@link StoredScope#read}.
     */
    static SourceScope fromJson(String json) {
        try {
            return of(JSON.readValue(json, ScopeDocument.class));
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw invalid("The scope cannot be read: " + rootMessage(e));
        }
    }

    static Library library() {
        return new Library();
    }

    private static void require(UUID id, String name) {
        if (id == null) {
            throw invalid("The scope needs a " + name);
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message.lines().findFirst().orElse("");
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "SCOPE_INVALID", message);
    }
}
