package com.personallibrary.catalog;

/** Where an identification field came from. {@code USER} fields are never overwritten by processing. */
public enum FieldSource {
    USER, PDF_METADATA, MODEL,
    /** Last resort for the title: the original file name. */
    FILENAME
}
