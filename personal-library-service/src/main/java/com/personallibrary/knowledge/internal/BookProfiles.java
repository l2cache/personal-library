package com.personallibrary.knowledge.internal;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.personallibrary.catalog.Author;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.Identification;
import com.personallibrary.knowledge.internal.BookProfile.OutlineEntry;
import com.personallibrary.knowledge.internal.BookProfile.Passage;
import com.personallibrary.organization.BookTagging;
import com.personallibrary.organization.TagSource;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Component;

/**
 * Reads the evidence of a book from the modules that own it (identification, the tags the owner gave, the section
 * tree, the opening chunks) and assembles the {@link BookProfile}.
 */
@Component
class BookProfiles {

    /** The sections whose titles say what the book is about; the contents, index and the like do not. */
    private static final Set<Kind> OUTLINE_KINDS = EnumSet.of(Kind.PART, Kind.CHAPTER, Kind.SECTION, Kind.APPENDIX);

    private final BookService books;
    private final BookTagging tagging;
    private final SectionService sections;
    private final BookIndex index;

    BookProfiles(BookService books, BookTagging tagging, SectionService sections, BookIndex index) {
        this.books = books;
        this.tagging = tagging;
        this.sections = sections;
        this.index = index;
    }

    BookProfile build(BookId bookId) {
        BookService.BookView view = books.view(bookId);
        Identification ident = view.book().identification();
        List<String> ownerTags = tagging.tagsOf(bookId).tags().stream().filter(t -> t.source() == TagSource.USER)
                .map(BookTagging.AssignedTag::name).toList();
        List<OutlineEntry> outline = sections.tree(bookId).filter(t -> t.source() != SectionTree.Source.SYNTHETIC)
                .map(BookProfiles::outline).orElse(List.of());
        List<Passage> opening = index.openingPassages(bookId, ClassifyRules.OPENING_CHARS).stream()
                .map(p -> new Passage(p.sectionTitle(), p.text())).toList();
        return BookProfile.assemble(new BookProfile.Inputs(ident.title(), ident.subtitle(),
                view.authors().stream().map(Author::displayName).toList(), ident.publisher(), ident.publicationYear(),
                ident.language(), ident.description(), ownerTags, outline, opening));
    }

    private static List<OutlineEntry> outline(SectionTree tree) {
        List<SectionTree.Section> shown = tree.sections().stream().filter(s -> OUTLINE_KINDS.contains(s.kind()))
                .toList();
        int base = shown.stream().mapToInt(SectionTree.Section::level).min().orElse(1);
        return shown.stream().map(s -> new OutlineEntry(s.title(), s.level() - base + 1)).toList();
    }
}
