package com.personallibrary.catalog.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService.BookView;
import com.personallibrary.catalog.FieldSource;
import com.personallibrary.catalog.IdentificationState;
import com.personallibrary.catalog.IdentField;
import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.catalog.PageRange;
import com.personallibrary.catalog.QuestionReadiness;
import com.personallibrary.storage.BlobInfo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A book as the API presents it. {@code sources} names the provenance of each identification field that has a value
 * (keys: TITLE, SUBTITLE, AUTHORS, EDITION, PUBLISHER, YEAR, ISBN, LANGUAGE, DESCRIPTION).
 *
 * @param version               the optimistic-locking version; send it back as {@code If-Match} when correcting
 * @param catalogReadyAt        null while the identification is pending
 * @param identificationState   how identification ended; {@code FALLBACK} means the model could not identify the book
 * @param identificationFailure why the model could not identify the book, set for {@code FALLBACK}
 * @param identificationCallId  the {@code llm_call} of the last identification attempt
 */
public record BookDetail(UUID id, String originalFilename, int pageCount, long sizeBytes, String sha256,
        IndexingStatus indexingStatus, Instant createdAt, @Schema(nullable = true) Instant catalogReadyAt, String title,
        @Schema(nullable = true) String subtitle, List<AuthorRef> authors, @Schema(nullable = true) String edition,
        @Schema(nullable = true) String publisher, @Schema(nullable = true) Integer publicationYear,
        @Schema(nullable = true) String isbn, @Schema(nullable = true) String language,
        @Schema(nullable = true) String description, Map<String, FieldSource> sources,
        IndexingMode indexingMode, List<PageRange> tocPages, boolean hasCover, long version,
        IdentificationState identificationState, @Schema(nullable = true) String identificationFailure,
        @Schema(nullable = true) UUID identificationCallId, @Schema(nullable = true) QuestionReadiness questions,
        @Schema(nullable = true) Instant discoveryReadyAt,
        @Schema(nullable = true) Integer discoveryGaps,
        @Schema(nullable = true) Integer discoverySkipped, @Schema(nullable = true) Integer discoveryParts) {

    public record AuthorRef(UUID id, String name) {
    }

    static BookDetail of(BookView view) {
        Book book = view.book();
        BlobInfo file = view.file();
        var identification = book.identification();
        Map<String, FieldSource> sources = identification.toMap().entrySet().stream()
                .filter(e -> e.getValue().value() != null)
                .collect(Collectors.toMap(e -> key(e.getKey()), e -> e.getValue().source(),
                        (a, b) -> a, java.util.LinkedHashMap::new));
        if (book.authorsSource() != null) {
            sources.put("AUTHORS", book.authorsSource());
        }
        return new BookDetail(book.id(), book.originalFilename(), book.pageCount(), file.sizeBytes(),
                file.sha256(), book.indexingStatus(), book.createdAt(), book.catalogReadyAt(),
                identification.title(), identification.subtitle(),
                view.authors().stream().map(a -> new AuthorRef(a.id(), a.displayName())).toList(), identification.edition(),
                identification.publisher(), identification.publicationYear(), identification.isbn(),
                identification.language(), identification.description(), sources,
                book.indexingMode(),
                PageRange.parse(book.tocPages()), view.hasCover(), book.version(),
                book.identificationStatus().state(), book.identificationStatus().failure(),
                book.identificationStatus().callId(), view.questions(), view.discoveryReadyAt(),
                view.discoveryGaps(), view.discoverySkipped(), view.discoveryParts());
    }

    private static String key(IdentField field) {
        return field.name();
    }
}
