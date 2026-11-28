package com.personallibrary.knowledge.web;

import java.time.Instant;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The model's tags and categories of a book: why they are there, and a new run. */
@RestController
@RequestMapping("/api/books/{bookId}/classification")
class ClassificationController {

    /**
     * {@code report} is the last finished run (null until one finished) and {@code completedAt} when it finished;
     * {@code running}: a run is queued or running, so the report may be about to change; {@code nextForceAt}: when
     * "ask the models again" is allowed next (null: now).
     */
    public record ClassificationResponse(@Schema(nullable = true) ClassificationReport report,
            @Schema(nullable = true) Instant completedAt, boolean running, @Schema(nullable = true) Instant nextForceAt) {
    }

    /** {@code queued} is false when the stage is queued or running already. */
    public record RerunResponse(boolean queued) {
    }

    private final ClassificationService classification;

    ClassificationController(ClassificationService classification) {
        this.classification = classification;
    }

    @Operation(summary = "What the last classification run found",
            description = "The proposals and what became of each, the tags assigned with their probabilities, the"
                    + " category decision and the calls (in the call log) that decided. While a new run is queued or"
                    + " running the last finished run stays (running is true).")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    ClassificationResponse report(@PathVariable UUID bookId) {
        ClassificationService.Status status = classification.status(new BookId(bookId));
        return new ClassificationResponse(status.report(), status.completedAt(), status.running(),
                status.nextForceAt());
    }

    @Operation(summary = "Classifies the book again",
            description = "Reuses every stored model answer whose inputs did not change, so it is cheap (a changed"
                    + " description, a new owner tag, new categories or a new prompt revision are asked again,"
                    + " nothing else). With force=true the stored answers are forgotten and every model is asked again,"
                    + " which is paid: refused (409 CLASSIFICATION_BUSY) while a run is queued or running and"
                    + " (429 CLASSIFICATION_COOLDOWN) for ten minutes after the last forced run. The model tags and"
                    + " categories are replaced by the result; the owner's tags, categories and removals stay.")
    @PostMapping(path = "/rerun", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    RerunResponse rerun(@PathVariable UUID bookId, @RequestParam(defaultValue = "false") boolean force) {
        BookId id = new BookId(bookId);
        return new RerunResponse(force ? classification.rerunForced(id) : classification.rerun(id));
    }
}
