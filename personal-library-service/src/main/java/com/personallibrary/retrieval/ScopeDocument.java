package com.personallibrary.retrieval;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A {@link SourceScope} as JSON: one flat object whose {@code kind} says which other components count. This is the
 * form that is stored (a conversation keeps it) and the form of the HTTP API. The reader is tolerant like
 * {@code CatalogCriteria}: a missing {@code version} is 1, unknown properties are ignored, components that do not
 * belong to the kind are ignored; a version this code does not know, or an unknown kind, is {@code SCOPE_INVALID}
 * because the scope could not be evaluated faithfully.
 *
 * <ul>
 *   <li>{@code LIBRARY}: no other component.</li>
 *   <li>{@code COLLECTION}: {@code collectionId}.</li>
 *   <li>{@code SELECTED_BOOKS}: {@code bookIds}.</li>
 *   <li>{@code BOOK}: {@code bookId}.</li>
 *   <li>{@code SECTION}: {@code bookId} and {@code sectionId}, or {@code locator}, or both ({@code sectionId} is tried
 *       first, then the locator).</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScopeDocument(
        @Schema(nullable = true) Integer version,
        ScopeKind kind,
        @Schema(nullable = true) UUID bookId,
        @Schema(nullable = true) List<UUID> bookIds,
        @Schema(nullable = true) UUID collectionId,
        @Schema(nullable = true) UUID sectionId,
        @Schema(nullable = true) SectionLocator locator) {
}
