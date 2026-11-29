package com.personallibrary.processing.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.HighlightService;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Where a stretch of a book's text is drawn: the highlight of a passage that is not a citation (a search result). */
@RestController
class HighlightController {

    /** @param status LOCATED, TEXT_CHANGED (the book's text is another generation now) or NOT_LOCATED */
    record HighlightResponse(String status, List<PageRects> pages) {
    }

    /** Rectangles as fractions (0..1) of the page crop box as displayed, origin top-left, y downwards. */
    record PageRects(int page, List<Rect> rects) {
    }

    record Rect(double x, double y, double width, double height) {
    }

    private final HighlightService highlights;

    HighlightController(HighlightService highlights) {
        this.highlights = highlights;
    }

    @Operation(summary = "The rectangles of a character range of the book's text",
            description = "Computed from the PDF when asked (nothing is stored). The range is in the text generation"
                    + " given; when the book has another generation now the answer is TEXT_CHANGED, and the span cannot be"
                    + " found again because only citations keep what is needed for that. 404 BOOK_NOT_FOUND.")
    @GetMapping(path = "/api/books/{id}/highlight", produces = MediaType.APPLICATION_JSON_VALUE)
    HighlightResponse highlight(@PathVariable UUID id, @RequestParam long generation, @RequestParam long start,
            @RequestParam long end) {
        HighlightService.Located located = highlights.rectangles(id, generation, start, end);
        String status = switch (located.outcome()) {
            case LOCATED -> "LOCATED";
            case TEXT_CHANGED -> "TEXT_CHANGED";
            case NOT_ALIGNED -> "NOT_LOCATED";
        };
        return new HighlightResponse(status, located.pages().stream().map(p -> new PageRects(p.page(),
                p.rects().stream().map(r -> new Rect(r.x(), r.y(), r.width(), r.height())).toList())).toList());
    }
}
