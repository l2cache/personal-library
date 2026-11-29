package com.personallibrary.catalog;

/**
 * How much of a book's own text a citation may quote ("excerpt where permitted"). A property of the book, chosen by
 * the owner; {@link #SHORT} unless changed.
 */
public enum ExcerptPolicy {
    /** The supporting passage as it is. */
    FULL,
    /** At most {@value #SHORT_LIMIT} characters of it, cut at a word. */
    SHORT,
    /** Nothing: the citation says that the excerpt is not permitted. */
    NONE;

    public static final int SHORT_LIMIT = 400;

    /**
     * The text a citation may show for a supporting passage, or null when this policy permits none (or there is no text).
     * Under {@link #SHORT} a longer text is cut at the last word that fits and ends with an ellipsis.
     */
    public String apply(String text) {
        if (this == NONE || text == null) {
            return null;
        }
        String clean = text.strip();
        if (clean.isEmpty()) {
            return null;
        }
        if (this == FULL || clean.codePointCount(0, clean.length()) <= SHORT_LIMIT) {
            return clean;
        }
        int end = clean.offsetByCodePoints(0, SHORT_LIMIT);
        String cut = clean.substring(0, end);
        int space = cut.lastIndexOf(' ');
        if (space > SHORT_LIMIT / 2) {
            cut = cut.substring(0, space);
        }
        return cut.stripTrailing() + "…";
    }
}
