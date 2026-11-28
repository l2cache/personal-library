package com.personallibrary.processing.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    private final BookIndex index;

    IndexingController(BookIndex index) {
        this.index = index;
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
