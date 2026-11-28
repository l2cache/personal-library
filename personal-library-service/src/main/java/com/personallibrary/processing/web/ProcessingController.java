package com.personallibrary.processing.web;

import java.util.UUID;

import com.personallibrary.processing.ProcessingService;
import com.personallibrary.shared.BookId;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{id}/processing")
class ProcessingController {

    private final ProcessingService processing;

    ProcessingController(ProcessingService processing) {
        this.processing = processing;
    }

    /** Stage list with status, timings and errors. {@code 404 BOOK_NOT_FOUND} for an unknown book. */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    ProcessingResponse get(@PathVariable UUID id) {
        return ProcessingResponse.of(processing.view(new BookId(id)));
    }

    /** Queues the failed stages again with a fresh attempt budget and returns the new state. */
    @PostMapping(path = "/retry", produces = MediaType.APPLICATION_JSON_VALUE)
    ProcessingResponse retry(@PathVariable UUID id) {
        processing.view(new BookId(id)); // 404 for an unknown book
        return ProcessingResponse.of(processing.retry(new BookId(id)));
    }
}
