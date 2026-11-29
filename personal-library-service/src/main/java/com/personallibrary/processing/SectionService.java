package com.personallibrary.processing;

import java.util.Optional;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.internal.Sections;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Service;

/**
 * Read access to the section tree built by {@code SECTION_MAP}; the port of chunking and of the reader. A tree is
 * served only while it belongs to the active text generation of the book: offsets of another generation would point
 * into other text.
 */
@Service
public class SectionService {

    private final BookService books;
    private final Sections sections;

    SectionService(BookService books, Sections sections) {
        this.books = books;
        this.sections = sections;
    }

    /**
     * The section tree of a book, empty until {@code SECTION_MAP} finished.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<SectionTree> tree(BookId bookId) {
        books.get(bookId);
        return sections.find(bookId);
    }

    /**
     * The path from the top level down to each of the sections (the section itself last), in one statement. For the
     * citation data of many passages; a section id that does not exist has no entry.
     */
    public java.util.Map<java.util.UUID, java.util.List<SectionTree.Section>> paths(
            java.util.Collection<java.util.UUID> sectionIds) {
        return sections.paths(sectionIds);
    }

    /**
     * The deepest section that holds a character of the book text (a passage, a citation), empty when the tree is
     * missing or not current.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<SectionTree.Section> sectionAt(BookId bookId, long charOffset) {
        books.get(bookId);
        return sections.sectionAt(bookId, charOffset);
    }
}
