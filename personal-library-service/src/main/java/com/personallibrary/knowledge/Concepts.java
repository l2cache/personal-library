package com.personallibrary.knowledge;

import com.personallibrary.shared.TextFolding;

/** How the names of concepts are compared and written for queries; shared by the stages and the readers of the graph. */
public final class Concepts {

    private Concepts() {
    }

    /** The text with the characters that mean something in a {@code LIKE} pattern escaped by a backslash. */
    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * The comparison key of a name: folded (case, accents), with every run of characters that is not a letter, a digit,
     * {@code +} or {@code #} reduced to one space, so "Domain-Driven Design" and "domain driven design" are one name and
     * "C++" and "C#" stay what they are. Empty for a name without any such character.
     */
    public static String normalize(String name) {
        String folded = TextFolding.key(name == null ? "" : name);
        return folded.replaceAll("[^\\p{L}\\p{N}+#]+", " ").strip();
    }

    /** A pgvector literal of the vector. */
    public static String literal(float[] values) {
        StringBuilder vector = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            vector.append(i == 0 ? "" : ",").append(values[i]);
        }
        return vector.append(']').toString();
    }
}
