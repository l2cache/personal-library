package com.personallibrary.knowledge.internal;

/** How the names of concepts and of referenced works are compared. */
final class Concepts {

    private Concepts() {
    }

    /**
     * The comparison key of a name: folded (case, accents), with every run of characters that is not a letter, a digit,
     * {@code +} or {@code #} reduced to one space, so "Domain-Driven Design" and "domain driven design" are one name and
     * "C++" and "C#" stay what they are. Empty for a name without any such character.
     */
    static String normalize(String name) {
        return com.personallibrary.knowledge.Concepts.normalize(name);
    }

    /** The text a concept is embedded as: its name and, when it has one, the description. */
    static String vectorText(String name, String description) {
        return description == null || description.isBlank() ? name : name + " - " + description;
    }

    /** A pgvector literal of the vector. */
    static String literal(float[] values) {
        return com.personallibrary.knowledge.Concepts.literal(values);
    }
}
