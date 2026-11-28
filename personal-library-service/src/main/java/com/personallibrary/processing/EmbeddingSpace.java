package com.personallibrary.processing;

/**
 * An embedding space: the vendor, the model and the vector size that produced a set of vectors. Vectors of different
 * spaces are never compared, never in one index and never in one query. {@code key} is {@code vendor/model}; it is
 * what other modules and the API use to name a space, {@code id} is the key of its rows.
 *
 * @param active whether this is the space new text is embedded in and questions are answered from
 */
public record EmbeddingSpace(int id, String key, String vendor, String model, int dimensions, boolean active) {

    public static String keyOf(String vendor, String model) {
        return vendor + "/" + model;
    }
}
