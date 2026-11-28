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

    /** True when nothing at all is set: the shape of an answer that identified nothing. */
    public boolean isEmpty() {
        return authors.stream().allMatch(a -> a == null || a.isBlank())
                && java.util.Arrays.stream(IdentField.values()).allMatch(f -> blank(value(f)));
    }

    /** True when there is a non-blank title. */
    public boolean hasTitle() {
        return !blank(title);
    }

    /** This candidate's values; where one is missing (blank, or no authors) the value of {@code fallback}. */
    public IdentificationCandidate orElse(IdentificationCandidate fallback) {
        return new IdentificationCandidate(pick(title, fallback.title), authors.isEmpty() ? fallback.authors : authors,
                pick(subtitle, fallback.subtitle), pick(edition, fallback.edition), pick(publisher, fallback.publisher),
                year != null ? year : fallback.year, pick(isbn, fallback.isbn), pick(language, fallback.language),
                pick(description, fallback.description));
    }

    private static String pick(String value, String fallback) {
        return blank(value) ? fallback : value;
    }

    private static boolean blank(Object value) {
        return value == null || (value instanceof String s && s.isBlank());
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
