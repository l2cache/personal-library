package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Combines what the owner supplied, what the model identified and what the PDF's own properties say. Per field the
 * first of these wins: owner ({@code USER}), model, PDF properties; the title falls back to the file name. A field the
 * owner supplied is never replaced, whatever the other origins say.
 */
public final class IdentificationMerge {

    /** The merged result: identification, the authors in order and where the author list came from. */
    public record Result(Identification identification, List<String> authors, FieldSource authorsSource) {
    }

    private IdentificationMerge() {
    }

    /** The model is needed unless the owner supplied both title and authors. */
    public static boolean needsModel(IdentificationCandidate supplied) {
        return blank(supplied.title()) || supplied.authors().stream().allMatch(IdentificationMerge::blank);
    }

    /**
     * @param supplied     what the owner typed (blank values count as not supplied)
     * @param model        the model's answer, {@link IdentificationCandidate#NONE} when it was not asked
     * @param pdf          the PDF info dictionary
     * @param filenameStem the original file name without directory and extension
     */
    public static Result merge(IdentificationCandidate supplied, IdentificationCandidate model,
            IdentificationCandidate pdf, String filenameStem) {
        Map<IdentField, Sourced> fields = new EnumMap<>(IdentField.class);
        for (IdentField field : IdentField.values()) {
            fields.put(field, pick(field, supplied, model, pdf));
        }
        if (fields.get(IdentField.TITLE).value() == null) {
            fields.put(IdentField.TITLE, new Sourced(filenameStem, FieldSource.FILENAME));
        }

        List<String> authors = cleanNames(supplied.authors());
        FieldSource authorsSource = FieldSource.USER;
        if (authors.isEmpty()) {
            authors = cleanNames(model.authors());
            authorsSource = FieldSource.MODEL;
        }
        if (authors.isEmpty()) {
            authors = cleanNames(pdf.authors());
            authorsSource = FieldSource.PDF_METADATA;
        }
        return new Result(Identification.of(fields), authors, authors.isEmpty() ? null : authorsSource);
    }

    /** Splits an author property such as "A. Smith; B. Jones" or "A and B" into names. */
    public static List<String> splitAuthors(String property) {
        if (blank(property)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (String part : property.split("\\s*(?:;|&|\\band\\b|\\bund\\b|\\n)\\s*", -1)) {
            if (!blank(part)) {
                names.add(part.strip());
            }
        }
        return names;
    }

    private static Sourced pick(IdentField field, IdentificationCandidate supplied, IdentificationCandidate model,
            IdentificationCandidate pdf) {
        Object user = clean(supplied.value(field));
        if (user != null) {
            return new Sourced(user, FieldSource.USER);
        }
        Object fromModel = clean(model.value(field));
        if (fromModel != null) {
            return new Sourced(fromModel, FieldSource.MODEL);
        }
        Object fromPdf = clean(pdf.value(field));
        return fromPdf != null ? new Sourced(fromPdf, FieldSource.PDF_METADATA) : new Sourced(null, null);
    }

    private static Object clean(Object value) {
        if (value instanceof String text) {
            return blank(text) ? null : text.strip();
        }
        return value;
    }

    private static List<String> cleanNames(List<String> names) {
        List<String> cleaned = new ArrayList<>();
        for (String name : names) {
            if (!blank(name) && cleaned.stream().noneMatch(
                    n -> n.toLowerCase(Locale.ROOT).equals(name.strip().toLowerCase(Locale.ROOT)))) {
                cleaned.add(name.strip());
            }
        }
        return cleaned;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
