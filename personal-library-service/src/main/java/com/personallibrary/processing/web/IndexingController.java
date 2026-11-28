package com.personallibrary.processing.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{id}/indexing")
class IndexingController {

    /**
     * The chunks of a book and its embeddings per space; {@code ready} says that every chunk is embedded in that
     * space. {@code active} is the space new questions are answered from.
     */
    record IndexingResponse(boolean chunked, boolean nothingToIndex, int chunks, long tokens, @Schema(nullable = true) Instant builtAt,
            List<SpaceResponse> spaces) {
    }

    record SpaceResponse(String key, String vendor, String model, int dimensions, boolean active, int embeddedChunks,
            int totalChunks, boolean ready, @Schema(nullable = true) Instant readyAt) {
    }

    /** The way the owner wants the book indexed from now on: {@code SYNC} (online calls now) or {@code BATCH}. */
    record ModeRequest(@Schema(implementation = IndexingMode.class) String mode) {
    }

    private final BookIndex index;
    private final ProcessingService processing;

    IndexingController(BookIndex index, ProcessingService processing) {
        this.index = index;
        this.processing = processing;
    }

    /**
     * Chooses how the remaining model work of the book is done and returns the processing state. Switching to
     * {@code SYNC} releases a stage that waits for a vendor batch: the batch is given up (answers that arrived are
     * kept) and the stage continues with online calls. {@code 404 BOOK_NOT_FOUND}, {@code 400 INDEXING_MODE_REQUIRED}, {@code 400 INDEXING_MODE_INVALID}.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ProcessingResponse setMode(@PathVariable UUID id, @RequestBody ModeRequest request) {
        if (request == null || request.mode() == null) {
            throw new com.personallibrary.shared.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "INDEXING_MODE_REQUIRED", "The indexing mode must be SYNC or BATCH");
        }
        IndexingMode mode;
        try {
            mode = IndexingMode.valueOf(request.mode());
        } catch (IllegalArgumentException e) {
            throw new com.personallibrary.shared.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "INDEXING_MODE_INVALID", "The indexing mode must be SYNC or BATCH, not '" + request.mode() + "'");
        }
        return ProcessingResponse.of(processing.switchMode(new BookId(id), mode));
    }

    /** {@code 404 BOOK_NOT_FOUND} for an unknown book; {@code chunked} is false until the chunks exist. */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    IndexingResponse get(@PathVariable UUID id) {
        return index.summary(new BookId(id)).map(s -> new IndexingResponse(true, s.chunks() == 0, s.chunks(), s.tokens(), s.builtAt(),
                s.spaces().stream().map(p -> new SpaceResponse(p.space().key(), p.space().vendor(),
                        p.space().model(), p.space().dimensions(), p.space().active(), p.embeddedChunks(),
                        p.totalChunks(), p.ready(), p.readyAt())).toList()))
                .orElseGet(() -> new IndexingResponse(false, false, 0, 0, null, List.of()));
    }
}
