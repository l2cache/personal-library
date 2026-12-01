package com.personallibrary.model;

import java.util.Locale;

/** What a model is used for. A vendor serves the roles it has an adapter for. */
public enum ModelRole {
    GENERATION, CLASSIFICATION, EMBEDDINGS, RERANKING;

    /** Lower-case name used in files and configuration. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ModelRole fromKey(String key) {
        for (ModelRole role : values()) {
            if (role.key().equals(key)) {
                return role;
            }
        }
        throw new IllegalArgumentException("Unknown model role: " + key);
    }
}
