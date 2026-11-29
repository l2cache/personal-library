package com.personallibrary.conversation;

import java.util.List;

import com.personallibrary.retrieval.FoundPassage;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A passage the model was given, without its text: the label the answer cites it by and where it is in which book.
 *
 * @param relevance probability the relevance filter gave, null when it did not judge the passage
 */
public record PassageView(String label, int rank, FoundPassage.BookRef book, @Schema(nullable = true) String chapterTitle,
        String sectionTitle, String headingPath, int pdfPageStart, int pdfPageEnd,
        @Schema(nullable = true) String printedPageStart, @Schema(nullable = true) String printedPageEnd,
        List<CitationGap> gaps, @Schema(nullable = true) Double relevance) {

    public PassageView {
        gaps = List.copyOf(gaps);
    }

    public static PassageView of(String label, FoundPassage p) {
        return new PassageView(label, p.rank(), p.book(), p.place().chapterTitle(), p.place().sectionTitle(),
                p.place().headingPath(), p.pdfPageStart(), p.pdfPageEnd(), p.printedPageStart(), p.printedPageEnd(),
                p.gaps().stream().map(CitationGap::of).toList(),
                p.relevance() == null ? null : p.relevance().probability());
    }
}
