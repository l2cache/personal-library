package com.personallibrary.shared;

/**
 * Shortening and cleaning of text that goes to a model or to the database. Java strings are UTF-16: a character outside
 * the BMP (math symbols, emoji) is two units, and a cut between them leaves a lone surrogate, which vendors reject
 * ("invalid Unicode text") and which cannot be encoded as UTF-8. Every truncation of such text goes through here.
 */
public final class SafeText {

    private SafeText() {
    }

    /** At most {@code max} UTF-16 units of the start of {@code text}, one fewer when the cut would split a pair. */
    public static String cut(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        int end = Math.max(0, max);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    /** {@link #cut} that marks the cut with an ellipsis (within {@code max}) and drops the whitespace before it. */
    public static String cutWithEllipsis(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return cut(text, Math.max(0, max - 1)).stripTrailing() + "…";
    }

    /** The last {@code max} UTF-16 units of {@code text}, starting at a whole character. */
    public static String tail(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        int start = text.length() - max;
        if (start < text.length() && Character.isLowSurrogate(text.charAt(start))) {
            start++;
        }
        return text.substring(start);
    }

    /**
     * The text a vendor accepts: NUL is dropped and every unpaired surrogate becomes U+FFFD. Returns the same instance
     * when nothing needs to change; null is null.
     */
    public static String forVendor(String text) {
        if (text == null) {
            return null;
        }
        int n = text.length();
        int i = 0;
        for (; i < n; i++) {
            char c = text.charAt(i);
            if (c == 0 || Character.isSurrogate(c)) {
                if (c != 0 && Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(text.charAt(i + 1))) {
                    i++;
                    continue;
                }
                break;
            }
        }
        if (i >= n) {
            return text;
        }
        StringBuilder out = new StringBuilder(n).append(text, 0, i);
        for (; i < n; i++) {
            char c = text.charAt(i);
            if (c == 0) {
                continue;
            }
            if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(text.charAt(i + 1))) {
                out.append(c).append(text.charAt(++i));
            } else if (Character.isSurrogate(c)) {
                out.append('�');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** {@link #forVendor} for every element; the same list when nothing changes. */
    public static java.util.List<String> forVendor(java.util.List<String> texts) {
        if (texts == null || texts.stream().noneMatch(t -> forVendor(t) != t)) {
            return texts;
        }
        return texts.stream().map(SafeText::forVendor).toList();
    }
}
