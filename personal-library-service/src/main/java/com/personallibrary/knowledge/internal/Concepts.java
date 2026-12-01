package com.personallibrary.knowledge.internal;

import com.personallibrary.shared.TextFolding;

/** How the names of concepts and of referenced works are compared. */
public final class Concepts {

    private Concepts() {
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

    /** The text a concept is embedded as: its name and, when it has one, the description. */
    static String vectorText(String name, String description) {
        return description == null || description.isBlank() ? name : name + " - " + description;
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
