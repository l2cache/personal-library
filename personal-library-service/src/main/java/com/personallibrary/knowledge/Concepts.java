package com.personallibrary.knowledge;

/** Small helpers of the concept queries. */
final class Concepts {

    private Concepts() {
    }

    /** The text with the characters that mean something in a {@code LIKE} pattern escaped by a backslash. */
    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
