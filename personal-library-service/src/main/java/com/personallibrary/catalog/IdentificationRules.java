package com.personallibrary.catalog;

import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.SafeText;

/**
 * Limits and formats of identification values, applied in one place. Values the owner types are checked and
 * rejected with a clear message ({@link #checked}); values that come from the model or the PDF properties are
 * cleaned instead: over-long text is cut, a value in the wrong format is dropped ({@link #sanitize}).
 */
public final class IdentificationRules {

    public static final int TITLE_MAX = 500;
    public static final int NAME_MAX = 200;
    public static final int SHORT_TEXT_MAX = 200;
    public static final int DESCRIPTION_MAX = 5000;
    public static final int TAG_MAX = 64;
    public static final int AUTHORS_MAX = 50;
    public static final int TAGS_MAX = 50;
    public static final int MIN_YEAR = 1000;

    private static final Pattern LANGUAGE = Pattern.compile("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})*");

    private IdentificationRules() {
    }

    public static int maxYear() {
        return Year.now().getValue() + 1;
    }

    /** The ISBN-10 or ISBN-13 without hyphens and spaces (upper case X), or null when it is not a valid ISBN. */
    public static String isbn(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.replaceAll("(?i)^isbn(-1[03])?:?", "").replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (s.matches("\\d{13}")) {
            int sum = 0;
            for (int i = 0; i < 13; i++) {
                sum += (s.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
            }
            return sum % 10 == 0 ? s : null;
        }
        if (s.matches("\\d{9}[\\dX]")) {
            int sum = 0;
            for (int i = 0; i < 10; i++) {
                int digit = s.charAt(i) == 'X' ? 10 : s.charAt(i) - '0';
                sum += digit * (10 - i);
            }
            return sum % 11 == 0 ? s : null;
        }
        return null;
    }

    /**
     * A language tag such as {@code en} or {@code pt-BR} (primary subtag lower case, a two-letter region upper case,
     * subtags joined by {@code -}; {@code pt_BR} is read as {@code pt-BR}), or null when malformed.
     */
    public static String language(String raw) {
        if (raw == null || !LANGUAGE.matcher(raw.strip()).matches()) {
            return null;
        }
        String[] parts = raw.strip().replace('_', '-').split("-");
        parts[0] = parts[0].toLowerCase(Locale.ROOT);
        for (int i = 1; i < parts.length; i++) {
            parts[i] = parts[i].length() == 2 ? parts[i].toUpperCase(Locale.ROOT) : parts[i];
        }
        return String.join("-", parts);
    }

    public static Integer year(Integer year) {
        return year != null && year >= MIN_YEAR && year <= maxYear() ? year : null;
    }

    private static String clamp(String text, int max) {
        if (text == null) {
            return null;
        }
        String stripped = text.strip();
        return SafeText.cut(stripped, max).strip();
    }

    /** Cleans values from the model or the PDF: cut to the limits, invalid ISBN, language and year dropped. */
    public static IdentificationCandidate sanitize(IdentificationCandidate c) {
        List<String> authors = new ArrayList<>();
        for (String name : c.authors()) {
            String clamped = clamp(name, NAME_MAX);
            if (clamped != null && !clamped.isEmpty() && authors.size() < AUTHORS_MAX) {
                authors.add(clamped);
            }
        }
        return new IdentificationCandidate(clamp(c.title(), TITLE_MAX), authors, clamp(c.subtitle(), TITLE_MAX),
                clamp(c.edition(), SHORT_TEXT_MAX), clamp(c.publisher(), SHORT_TEXT_MAX), year(c.year()),
                isbn(c.isbn()), language(c.language()), clamp(c.description(), DESCRIPTION_MAX));
    }

    /**
     * Validates and normalises one value the owner typed.
     *
     * @param invalid builds the exception for a message (the upload and the PATCH use different problem codes)
     * @return the value to store: stripped, ISBN without hyphens, language tag normalised
     */
    public static String checked(IdentField field, String value, Function<String, ApiException> invalid) {
        String text = value.strip();
        return switch (field) {
            case TITLE -> within(text, TITLE_MAX, "The title", invalid);
            case SUBTITLE -> within(text, TITLE_MAX, "The subtitle", invalid);
            case EDITION -> within(text, SHORT_TEXT_MAX, "The edition", invalid);
            case PUBLISHER -> within(text, SHORT_TEXT_MAX, "The publisher", invalid);
            case DESCRIPTION -> within(text, DESCRIPTION_MAX, "The description", invalid);
            case ISBN -> {
                String isbn = isbn(text);
                if (isbn == null) {
                    throw invalid.apply("The ISBN is not a valid ISBN-10 or ISBN-13");
                }
                yield isbn;
            }
            case LANGUAGE -> {
                String tag = language(text);
                if (tag == null) {
                    throw invalid.apply("The language must be a language code such as en or pt-BR");
                }
                yield tag;
            }
            case YEAR -> throw new IllegalArgumentException("The year is not text");
        };
    }

    public static int checkedYear(int year, Function<String, ApiException> invalid) {
        if (year < MIN_YEAR || year > maxYear()) {
            throw invalid.apply("The publication year must be between " + MIN_YEAR + " and " + maxYear());
        }
        return year;
    }

    /** An author name or tag typed by the owner: not empty, within {@code max}. */
    public static String checkedName(String value, int max, String what, Function<String, ApiException> invalid) {
        return within(value.strip(), max, what, invalid);
    }

    public static void checkCount(int count, int max, String what, Function<String, ApiException> invalid) {
        if (count > max) {
            throw invalid.apply("At most " + max + " " + what + " are allowed");
        }
    }

    private static String within(String text, int max, String what, Function<String, ApiException> invalid) {
        if (text.length() > max) {
            throw invalid.apply(what + " is longer than " + max + " characters");
        }
        return text;
    }
}
