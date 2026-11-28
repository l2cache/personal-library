package com.personallibrary.processing.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{id}/sections")
class SectionsController {

    private final SectionService sections;

    SectionsController(SectionService sections) {
        this.sections = sections;
    }

    /**
     * The chapters and sections of a book in document order (parents before children). {@code source} is null and
     * {@code sections} empty until the section stage finished. {@code 404 BOOK_NOT_FOUND} for an unknown book.
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    SectionsResponse get(@PathVariable UUID id) {
        return sections.tree(new BookId(id)).map(SectionsResponse::of)
                .orElseGet(() -> new SectionsResponse(null, List.of()));
    }

    /**
     * @param source TOC, OUTLINE, HEADINGS or SYNTHETIC: where the tree comes from
     */
    record SectionsResponse(@Schema(nullable = true) String source, List<SectionResponse> sections) {

        static SectionsResponse of(SectionTree tree) {
            return new SectionsResponse(tree.source().name(), tree.sections().stream().map(SectionResponse::of).toList());
        }
    }

    /**
     * A section. The page and character fields are null when the section's start could not be placed
     * ({@code pageBasis} UNRESOLVED). {@code printedPageLabel} is the page as printed, null when the book shows none.
     * {@code kind}: FRONT_MATTER, CONTENTS, PART, CHAPTER, SECTION, APPENDIX, BIBLIOGRAPHY, INDEX, GLOSSARY or
     * BACK_MATTER. {@code pageBasis}: LABEL, INTERPOLATED, OFFSET, OUTLINE, SCAN, HEADING, IMPLIED (front matter,
     * contents and back matter the service derived), SYNTHETIC or UNRESOLVED; {@code kindBasis}: DECISION,
     * HEURISTIC or DEFAULT. {@code startBasis} says how the first character was found: HEADING (the title is a line
     * of the page), POSITION (the line the PDF outline points to), PAGE_START (the heading was not found on the
     * page), SHARED (not told apart from an earlier section on the same page; the page is known and the range is
     * empty), IMPLIED (a section the service derived) or NONE (unresolved).
     */
    record SectionResponse(UUID id, @Schema(nullable = true) UUID parentId, int ordinal, int level, String kind,
            String kindBasis, String title, @Schema(nullable = true) String printedPageLabel,
            @Schema(nullable = true) Integer pdfPageStart, @Schema(nullable = true) Integer pdfPageEnd,
            @Schema(nullable = true) Long charStart, @Schema(nullable = true) Long charEnd, String pageBasis,
            String startBasis) {

        static SectionResponse of(SectionTree.Section s) {
            return new SectionResponse(s.id(), s.parentId(), s.ordinal(), s.level(), s.kind().name(),
                    s.kindBasis().name(), s.title(), s.printedPageLabel(), s.pdfPageStart(), s.pdfPageEnd(),
                    s.charStart(), s.charEnd(), s.pageBasis().name(), s.startBasis().name());
        }
    }
}
