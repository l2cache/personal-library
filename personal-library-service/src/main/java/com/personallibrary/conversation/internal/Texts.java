package com.personallibrary.conversation.internal;

/** Cutting text without splitting a character that is a surrogate pair. */
public final class Texts {

    private Texts() {
    }

    /** The first {@code max} UTF-16 units of {@code text}, or one fewer when that would split a surrogate pair. */
    public static String cut(String text, int max) {
        return com.personallibrary.shared.SafeText.cut(text, max);
    }

    /** The last {@code max} UTF-16 units of {@code text}, starting at a whole character. */
    public static String tail(String text, int max) {
        return com.personallibrary.shared.SafeText.tail(text, max);
    }
}
