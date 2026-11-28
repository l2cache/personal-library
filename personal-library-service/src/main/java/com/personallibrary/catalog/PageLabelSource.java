package com.personallibrary.catalog;

/** Where the printed page labels of a book come from. */
public enum PageLabelSource {
    /** The PDF's own {@code /PageLabels} tree. */
    PDF_PAGE_LABELS,
    /** The PDF defines no labels. */
    NONE
}
