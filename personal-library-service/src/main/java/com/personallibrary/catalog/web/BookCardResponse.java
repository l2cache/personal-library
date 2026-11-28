package com.personallibrary.catalog.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.BookService.BookCard;
import com.personallibrary.catalog.IdentificationState;
import com.personallibrary.catalog.IndexingStatus;

/** A line of the catalog grid: what a cover card shows. */
public record BookCardResponse(UUID id, String title, List<String> authors, String originalFilename, int pageCount,
        IndexingStatus indexingStatus, IdentificationState identificationState, Instant catalogReadyAt,
        boolean hasCover) {

    static BookCardResponse of(BookCard card) {
        return new BookCardResponse(card.id(), card.title(), card.authors(), card.originalFilename(),
                card.pageCount(), card.indexingStatus(), card.identificationState(), card.catalogReadyAt(),
                card.hasCover());
    }
}
