package com.personallibrary.catalog;

/** A field value together with where it came from. */
public record Sourced(Object value, FieldSource source) {
}
