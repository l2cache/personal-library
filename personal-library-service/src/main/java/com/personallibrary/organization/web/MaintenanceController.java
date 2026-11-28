package com.personallibrary.organization.web;

import java.util.UUID;

import com.personallibrary.organization.CardFacetProjector;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Maintenance of what the organization module derives. */
@RestController
@RequestMapping("/api/maintenance")
class MaintenanceController {

    /** How many catalog cards were rewritten. */
    public record RebuildResponse(int rebuilt) {
    }

    private final CardFacetProjector facets;

    MaintenanceController(CardFacetProjector facets) {
        this.facets = facets;
    }

    @Operation(summary = "Rebuilds the organization facets of the catalog cards from their sources",
            description = "Favourite, reading status, tags and categories of the cards are derived from reading_state,"
                    + " book_tag and book_category. Idempotent: on a consistent library nothing changes. Rebuilds"
                    + " the card of one book with bookId, otherwise every card.")
    @PostMapping(path = "/card-facets", produces = MediaType.APPLICATION_JSON_VALUE)
    RebuildResponse rebuild(@RequestParam(name = "bookId", required = false) UUID bookId) {
        if (bookId != null) {
            return new RebuildResponse(facets.rebuild(bookId) ? 1 : 0);
        }
        return new RebuildResponse(facets.rebuildAll());
    }
}
