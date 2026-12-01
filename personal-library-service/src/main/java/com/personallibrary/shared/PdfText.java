package com.personallibrary.shared;

/**
 * The one gate for strings that come out of a PDF (page text, outline titles, page labels, document properties,
 * lines read for headings). A PDF can hold any bytes in a string: PostgreSQL text cannot store U+0000, and a title
 * encoded in UTF-16 but read as single bytes ({@code "T\0i\0t\0l\0e"}) arrives full of NUL.
 */
public final class PdfText {

    private PdfText() {
    }

    /**
     * Line endings are {@code \n}; NUL and every other control character except tab and newline are dropped (so a
     * UTF-16 string read as bytes becomes the plain title, in either byte order); unpaired surrogates become U+FFFD.
     * Nothing is trimmed; null is null.
     */
    public static String sanitise(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') {
                    continue;
                }
                out.append('\n');
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1))) {
                    out.append(c).append(raw.charAt(++i));
                } else {
                    out.append('�');
                }
            } else if (Character.isLowSurrogate(c)) {
                out.append('�');
            } else if (c == '\n' || c == '\t' || !Character.isISOControl(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }
}
