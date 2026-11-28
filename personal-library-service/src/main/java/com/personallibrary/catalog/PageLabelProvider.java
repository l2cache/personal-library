package com.personallibrary.catalog;

import java.util.Optional;

import com.personallibrary.shared.BookId;

/**
 * A source of printed page labels that is better than reading the PDF's own tree on every request, for example the
 * labels stored by the processing pipeline. {@link PageLabelService} asks every provider in turn and falls back to the
 * PDF when none has an answer.
 */
public interface PageLabelProvider {

    /** The labels of the book, empty when this source does not know them (yet). */
    Optional<PageLabels> find(BookId bookId, int pageCount);
}
