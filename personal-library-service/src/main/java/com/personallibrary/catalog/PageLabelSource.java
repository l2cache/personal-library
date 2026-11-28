package com.personallibrary.catalog;

/** Where the printed page labels of a book come from. */
public enum PageLabelSource {
    /** The PDF's own {@code /PageLabels} tree. */
    PDF_PAGE_LABELS,
    /** Page numbers read from the headers and footers of the pages and fitted into runs. */
    HEADER_FOOTER,
    /** Printed labels derived from the table of contents: its entries fit one offset between PDF and printed pages. */
    TOC_OFFSET,
    /** No labels are known. */
    NONE
}
