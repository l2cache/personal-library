package com.personallibrary.knowledge.web;

import java.util.UUID;

import com.personallibrary.knowledge.BookSummaries;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The summaries of a book for reading: no model is asked. */
@RestController
@RequestMapping(path = "/api/books/{bookId}/summaries", produces = MediaType.APPLICATION_JSON_VALUE)
class SummariesController {

    private final BookSummaries summaries;

    SummariesController(BookSummaries summaries) {
        this.summaries = summaries;
    }

    @Operation(summary = "The summaries of a book with its sections",
            description = "The summary of the whole book and the sections that hold the book's own text in reading order,"
                    + " each with whether it has a summary of its own (its length, whether the model saw only a sample of"
                    + " its passages), a gap with the reason, or why it has none (a part, folded into the chapter above,"
                    + " too small). The state of the summarising stage explains an absence. The text of a section is read"
                    + " with the branch endpoint. 404 BOOK_NOT_FOUND.")
    @GetMapping
    BookSummaries.SummaryOverview overview(@PathVariable UUID bookId) {
        return summaries.overview(new BookId(bookId));
    }

    @Operation(summary = "The summaries of a section and the sections below it",
            description = "The summary text of the section and, unless subtree is false, of the sections below it in"
                    + " reading order (at most 200), each with the passages it rests on as reader links."
                    + " 404 BOOK_NOT_FOUND, 404 SECTION_NOT_FOUND.")
    @GetMapping("/sections/{sectionId}")
    BookSummaries.SummaryBranch branch(@PathVariable UUID bookId, @PathVariable UUID sectionId,
            @RequestParam(defaultValue = "true") boolean subtree) {
        return summaries.branch(new BookId(bookId), sectionId, subtree);
    }
}
