package com.personallibrary.catalog.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.BatchHint;
import com.personallibrary.catalog.QuestionReadiness;

import com.personallibrary.catalog.CatalogSearch.BookCard;
import com.personallibrary.catalog.IdentificationState;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.catalog.ReadingStatus;

/** A line of the catalog grid: what a cover card shows. */
public record BookCardResponse(UUID id, String title, List<String> authors, String originalFilename, int pageCount,
        IndexingStatus indexingStatus, IdentificationState identificationState, Instant catalogReadyAt,
        boolean hasCover, boolean favorite, ReadingStatus readingStatus,
        @io.swagger.v3.oas.annotations.media.Schema(nullable = true) QuestionReadiness questions,
        @io.swagger.v3.oas.annotations.media.Schema(nullable = true) BatchHint batch,
        @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant discoveryReadyAt) {

    static BookCardResponse of(BookCard card) {
        return new BookCardResponse(card.id(), card.title(), card.authors(), card.originalFilename(),
                card.pageCount(), card.indexingStatus(), card.identificationState(), card.catalogReadyAt(),
                card.hasCover(), card.favorite(), card.readingStatus(), card.questions(), card.batch(), card.discoveryReadyAt());
    }
}
