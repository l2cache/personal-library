package com.personallibrary.shared;

import java.text.Normalizer;
import java.util.Locale;

/**
 * How names are compared: one definition shared by authors and tags (and any other name that is matched by identity).
 *
 * <p>Case is folded, Unicode is normalised (compatibility forms such as full-width letters, ligatures and
 * circled digits become their plain equivalents), and accents are removed only from Latin, Greek and Cyrillic letters.
 * In other scripts (Devanagari, Arabic, Hebrew, Thai, ...) combining marks carry meaning and are kept.
 */
public final class TextFolding {

    private TextFolding() {
    }

    /** Removes control characters (a NUL byte cannot be stored by PostgreSQL) and trims; null is empty. */
    public static String clean(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> out.appendCodePoint(Character.isISOControl(cp) && !Character.isWhitespace(cp)
                ? ' ' : cp));
        return out.toString().strip();
    }

    /** NFC form with whitespace runs collapsed to one space: the way a name is displayed and stored. */
    public static String display(String name) {
        return Normalizer.normalize(clean(name).replaceAll("\\s+", " "), Normalizer.Form.NFC);
    }

    /**
     * The comparison key of a name: NFKC, lower case, accents of Latin/Greek/Cyrillic letters removed, whitespace
     * collapsed. {@code "Café"}, {@code "CAFE"} and {@code "ｃａｆé"} share one key.
     */
    public static String key(String name) {
        return fold(Normalizer.normalize(display(name), Normalizer.Form.NFKC));
    }

    /** {@link #key} without the NFKC step, for names where compatibility characters are kept (authors). */
    public static String fold(String text) {
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(decomposed.length());
        boolean foldMarks = false;
        for (int i = 0; i < decomposed.length(); ) {
            int cp = decomposed.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            boolean mark = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
            if (mark) {
                if (!foldMarks) {
                    out.appendCodePoint(cp);
                }
                continue;
            }
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            foldMarks = script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.GREEK
                    || script == Character.UnicodeScript.CYRILLIC;
            out.appendCodePoint(cp);
        }
        String composed = Normalizer.normalize(out.toString(), Normalizer.Form.NFC);
        return composed.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
}
