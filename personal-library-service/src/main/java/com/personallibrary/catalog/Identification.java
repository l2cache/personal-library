package com.personallibrary.catalog;

import java.util.EnumMap;
import java.util.Map;

import org.springframework.data.relational.core.mapping.Column;

/**
 * What identifies a book besides its authors, each field with its provenance. Embedded in {@link Book} (columns
 * {@code title}, {@code title_source}, ...). A null value has a null source. Use {@link #toMap()} and {@link #of}
 * to work with the fields generically.
 */
public record Identification(
        String title, FieldSource titleSource,
        String subtitle, FieldSource subtitleSource,
        String edition, FieldSource editionSource,
        String publisher, FieldSource publisherSource,
        @Column("published_year") Integer publicationYear, FieldSource yearSource,
        String isbn, FieldSource isbnSource,
        String language, FieldSource languageSource,
        String description, FieldSource descriptionSource) {

    public static Identification of(Map<IdentField, Sourced> fields) {
        return new Identification(
                text(fields, IdentField.TITLE), source(fields, IdentField.TITLE),
                text(fields, IdentField.SUBTITLE), source(fields, IdentField.SUBTITLE),
                text(fields, IdentField.EDITION), source(fields, IdentField.EDITION),
                text(fields, IdentField.PUBLISHER), source(fields, IdentField.PUBLISHER),
                (Integer) value(fields, IdentField.YEAR), source(fields, IdentField.YEAR),
                text(fields, IdentField.ISBN), source(fields, IdentField.ISBN),
                text(fields, IdentField.LANGUAGE), source(fields, IdentField.LANGUAGE),
                text(fields, IdentField.DESCRIPTION), source(fields, IdentField.DESCRIPTION));
    }

    /**
     * True when the title is the owner's or the model's. This is the minimum of an identified book: a title that is
     * only the PDF property or the file name is what the book had before any identification.
     */
    public boolean hasIdentifiedTitle() {
        return titleSource == FieldSource.USER || titleSource == FieldSource.MODEL;
    }

    /** The values that carry the given provenance, as a candidate (authors are not part of the identification). */
    public IdentificationCandidate with(FieldSource source, java.util.List<String> authors) {
        Map<IdentField, Sourced> fields = toMap();
        java.util.function.Function<IdentField, Object> pick = f ->
                fields.get(f).source() == source ? fields.get(f).value() : null;
        return new IdentificationCandidate((String) pick.apply(IdentField.TITLE), authors,
                (String) pick.apply(IdentField.SUBTITLE), (String) pick.apply(IdentField.EDITION),
                (String) pick.apply(IdentField.PUBLISHER), (Integer) pick.apply(IdentField.YEAR),
                (String) pick.apply(IdentField.ISBN), (String) pick.apply(IdentField.LANGUAGE),
                (String) pick.apply(IdentField.DESCRIPTION));
    }

    /** Every field, including those without a value. */
    public Map<IdentField, Sourced> toMap() {
        Map<IdentField, Sourced> map = new EnumMap<>(IdentField.class);
        map.put(IdentField.TITLE, new Sourced(title, titleSource));
        map.put(IdentField.SUBTITLE, new Sourced(subtitle, subtitleSource));
        map.put(IdentField.EDITION, new Sourced(edition, editionSource));
        map.put(IdentField.PUBLISHER, new Sourced(publisher, publisherSource));
        map.put(IdentField.YEAR, new Sourced(publicationYear, yearSource));
        map.put(IdentField.ISBN, new Sourced(isbn, isbnSource));
        map.put(IdentField.LANGUAGE, new Sourced(language, languageSource));
        map.put(IdentField.DESCRIPTION, new Sourced(description, descriptionSource));
        return map;
    }

    private static Object value(Map<IdentField, Sourced> fields, IdentField field) {
        Sourced sourced = fields.get(field);
        return sourced == null ? null : sourced.value();
    }

    private static String text(Map<IdentField, Sourced> fields, IdentField field) {
        Object value = value(fields, field);
        return value == null ? null : value.toString();
    }

    private static FieldSource source(Map<IdentField, Sourced> fields, IdentField field) {
        Sourced sourced = fields.get(field);
        return sourced == null || sourced.value() == null ? null : sourced.source();
    }
}
