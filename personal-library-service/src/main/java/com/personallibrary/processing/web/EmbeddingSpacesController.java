package com.personallibrary.processing.web;

import com.personallibrary.processing.internal.EmbeddingSwitch;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The embedding spaces and switching between them. */
@RestController
@RequestMapping(path = "/api/embedding-spaces", produces = MediaType.APPLICATION_JSON_VALUE)
class EmbeddingSpacesController {

    private final EmbeddingSwitch embeddingSwitch;

    EmbeddingSpacesController(EmbeddingSwitch embeddingSwitch) {
        this.embeddingSwitch = embeddingSwitch;
    }

    @Operation(summary = "The embedding spaces",
            description = "Every embedding model of the catalog as a space: ACTIVE (questions are answered from it), "
                    + "BACKFILLING (a switch to it is under way, with its progress and cost), INACTIVE (keeps its "
                    + "vectors) or AVAILABLE (never used); per space how many books are ready for questions in it, "
                    + "whether its model can be called and, for an INACTIVE space, whether it holds vectors (holdsVectors).")
    @GetMapping
    EmbeddingSwitch.EmbeddingSpacesOverview list() {
        return embeddingSwitch.overview();
    }

    @Operation(summary = "Switches to an embedding space",
            description = "The space is {vendor}/{model} of the catalog. It becomes BACKFILLING: every book is embedded "
                    + "there too and the concepts of the knowledge graph as well, while questions are still answered "
                    + "from the active space; when everything is complete the spaces swap and this one is ACTIVE. "
                    + "Activating the active space ends a switch under way; activating a space that holds all the "
                    + "vectors swaps at once. 404 EMBEDDING_SPACE_UNKNOWN, 409 EMBEDDING_SPACE_UNAVAILABLE (no API "
                    + "key), 409 EMBEDDING_SWITCH_BUSY (try again in a moment).")
    @PostMapping("/{vendor}/{model}/activate")
    EmbeddingSwitch.EmbeddingSpacesOverview activate(@PathVariable String vendor, @PathVariable String model) {
        return embeddingSwitch.activate(vendor, model);
    }

    @Operation(summary = "What an embedding space holds",
            description = "The exact number of chunk, concept and tag vectors of a registered space and the approximate "
                    + "size they and the chunk index take. 404 EMBEDDING_SPACE_UNKNOWN for a space never registered.")
    @GetMapping("/{vendor}/{model}/holdings")
    EmbeddingSwitch.EmbeddingHoldings holdings(@PathVariable String vendor, @PathVariable String model) {
        return embeddingSwitch.holdings(vendor, model);
    }

    @Operation(summary = "Deletes the vectors of an inactive embedding space",
            description = "Frees the space of a model that is no longer wanted: its chunk, concept and tag vectors, its "
                    + "per-book states and its HNSW index are deleted (in batches; the active space is not touched). "
                    + "The space stays registered and empty; activating it again embeds the library from scratch at "
                    + "the vendor's cost. 404 EMBEDDING_SPACE_UNKNOWN, 409 EMBEDDING_SPACE_ACTIVE, 409 "
                    + "EMBEDDING_SPACE_BACKFILLING (cancel the switch first), 409 EMBEDDING_SWITCH_BUSY.")
    @DeleteMapping("/{vendor}/{model}")
    EmbeddingSwitch.EmbeddingSpaceDeletion delete(@PathVariable String vendor, @PathVariable String model) {
        return embeddingSwitch.delete(vendor, model);
    }

    @Operation(summary = "Ends a switch under way",
            description = "The filling space becomes INACTIVE and keeps what it holds; the active space is unchanged.")
    @PostMapping("/backfill/cancel")
    EmbeddingSwitch.EmbeddingSpacesOverview cancel() {
        return embeddingSwitch.cancel();
    }
}
