package com.personallibrary.catalog.web;

import java.util.List;

import com.personallibrary.catalog.PageLabelSource;
import com.personallibrary.catalog.PageLabels;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Printed page labels of a book: {@code labels[i]} belongs to PDF page {@code i + 1} and is null when that page has
 * no label.
 */
public record PageLabelsResponse(PageLabelSource source,
        @ArraySchema(schema = @Schema(nullable = true)) List<String> labels) {

    static PageLabelsResponse of(PageLabels labels) {
        return new PageLabelsResponse(labels.source(), labels.labels());
    }
}
