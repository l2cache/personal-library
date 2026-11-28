package com.personallibrary.catalog;

import java.util.List;

/** Identification values from one origin (the owner, the PDF's properties, the model); any part may be null or empty. */
public record IdentificationCandidate(String title, List<String> authors, String subtitle, String edition,
        String publisher, Integer year, String isbn, String language, String description) {

    public static final IdentificationCandidate NONE = new IdentificationCandidate(null, List.of(), null, null, null,
            null, null, null, null);

    public IdentificationCandidate {
        authors = authors == null ? List.of() : List.copyOf(authors);
    }

    Object value(IdentField field) {
        return switch (field) {
            case TITLE -> title;
            case SUBTITLE -> subtitle;
            case EDITION -> edition;
            case PUBLISHER -> publisher;
            case YEAR -> year;
            case ISBN -> isbn;
            case LANGUAGE -> language;
            case DESCRIPTION -> description;
        };
    }
}
