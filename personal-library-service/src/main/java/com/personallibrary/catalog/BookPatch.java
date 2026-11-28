package com.personallibrary.catalog;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Corrections of a book's metadata. A null component leaves the field unchanged; an empty string (or, for the year, a
 * value of 0 or less) clears an optional field; an empty author list clears the authors. Every field that is set
 * gets the provenance {@link FieldSource#USER}. {@code tags} replaces the user's tags of the book (model tags are
 * untouched).
 */
public record BookPatch(@Schema(nullable = true) String title, @Schema(nullable = true) String subtitle,
        @Schema(nullable = true) List<String> authors, @Schema(nullable = true) String edition,
        @Schema(nullable = true) String publisher, @Schema(nullable = true) Integer publicationYear,
        @Schema(nullable = true) String isbn, @Schema(nullable = true) String language,
        @Schema(nullable = true) String description, @Schema(nullable = true) List<String> tags) {
}
