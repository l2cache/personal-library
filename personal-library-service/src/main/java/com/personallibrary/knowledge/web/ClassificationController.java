package com.personallibrary.knowledge.web;

import java.util.UUID;

import com.personallibrary.knowledge.ClassificationReport;
import com.personallibrary.knowledge.ClassificationService;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The model's tags and categories of a book: why they are there, and a new run. */
@RestController
@RequestMapping("/api/books/{bookId}/classification")
class ClassificationController {

    /** {@code report} is null until a run finished. */
    public record ClassificationResponse(@Schema(nullable = true) ClassificationReport report) {
    }

    /** {@code queued} is false when the stage is running or waiting already. */
    public record RerunResponse(boolean queued) {
    }

    private final ClassificationService classification;

    ClassificationController(ClassificationService classification) {
        this.classification = classification;
    }

    @Operation(summary = "What the last classification run found",
            description = "The proposals and what became of each, the tags assigned with their probabilities, the"
                    + " category decision and the calls (in the call log) that decided.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    ClassificationResponse report(@PathVariable UUID bookId) {
        return new ClassificationResponse(classification.report(new BookId(bookId)).orElse(null));
    }

    @Operation(summary = "Classifies the book again",
            description = "Asks the models again (stored answers are not reused). The model tags and categories of the"
                    + " book are replaced by the new result; the owner's tags, categories and removals stay.")
    @PostMapping(path = "/rerun", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    RerunResponse rerun(@PathVariable UUID bookId) {
        return new RerunResponse(classification.rerun(new BookId(bookId)));
    }
}
