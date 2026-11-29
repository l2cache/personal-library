package com.personallibrary.conversation.internal;

/** Cutting text without splitting a character that is a surrogate pair. */
public final class Texts {

    private Texts() {
    }

    /** The first {@code max} UTF-16 units of {@code text}, or one fewer when that would split a surrogate pair. */
    public static String cut(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        int end = max;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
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
}
